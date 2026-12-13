package com.energy.iot.simulator;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.device.service.TelemetryService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * dev 遥测模拟器（Wave D 演示数据源，生产禁用）。
 *
 * <p><b>性质与边界</b>：仅当 {@code energy.simulator.enabled=true} 时装配
 * （默认不存在即关闭；application-dev.yml 开启，prod 显式 false）。这是
 * 开发/演示环境的<b>合成数据源</b>，生产环境严禁开启，否则会向时序表写入
 * 伪造遥测、毒化计费与收益输入。</p>
 *
 * <p><b>数据来源走真实管道</b>：直接调用 {@link TelemetryService#report}
 * （MQTT 无鉴权路径签名），只省去传输层鉴权，管道下游——TelemetryBuffer
 * 批量落库、last_heartbeat/在线状态刷新、告警链评估——与真实设备完全同路。
 * 设备在线状态由 TelemetryBuffer 冲刷时自动置 online，模拟器无需额外处理。</p>
 *
 * <p>对库中已注册设备按 product_template.category 发物模型对齐指标
 * （曲线逻辑与各指标口径见 {@link SimulatorCurveEngine}）。累计口径指标
 * （电表 importKwh、充电桩 chargeKwh）启动时从 device_telemetry 的 MAX 起步，
 * 重启不回退；PCS 充放电量为逐拍增量，不依赖此基值。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "energy.simulator.enabled", havingValue = "true")
@RequiredArgsConstructor
public class TelemetrySimulator {

    private final TelemetryService telemetryService;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final ProductTemplateMapper productTemplateMapper;
    private final JdbcTemplate jdbcTemplate;

    /** 模拟上报周期（秒），须与 @Scheduled 周期一致，决定累计量的差分步长 */
    @Value("${energy.simulator.interval-seconds:30}")
    private long intervalSeconds;

    /**
     * MQTT 发布模式：true 且 MQTT 出站通道可用时，模拟器经 broker 发布
     * energy/{sn}/telemetry 走真实传输管道（MQTT 接入→总线→落库）；
     * 默认 false 保持直连 report（历史行为）。
     */
    @Value("${energy.simulator.mqtt-publish:false}")
    private boolean mqttPublish;

    /** MQTT 出站通道（mqtt.enabled=true 时由 MqttConfig 提供；否则为 null） */
    @Autowired(required = false)
    @Qualifier("mqttOutboundChannel")
    private MessageChannel mqttOutboundChannel;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** SN → 曲线引擎（含累计读数与充电会话状态） */
    private final Map<String, SimulatorCurveEngine> engines = new ConcurrentHashMap<>();

    /** 配置错误 fail-fast：interval 非法时在启动期报错，而不是调度期静默死亡 */
    @PostConstruct
    void validateInterval() {
        if (intervalSeconds <= 0) {
            throw new IllegalStateException(
                    "energy.simulator.interval-seconds 必须 > 0，当前: " + intervalSeconds);
        }
    }

    /**
     * 每个周期对全部已注册设备各推一拍并走真实管道上报。
     */
    @Scheduled(fixedDelayString = "#{${energy.simulator.interval-seconds:30} * 1000}")
    public void simulate() {
        Map<String, String> snCategory = loadSnCategory();
        if (snCategory.isEmpty()) {
            return;
        }
        // 让位真实设备：最近 10 分钟内被真实通道（MQTT 设备/API-Key）上报过的 SN
        // 不做合成上报——两路数据源对同一累计量写不同基线会污染差分口径
        //（0→1 走查 R65 实测：charge_session 电量差分被交错写入打乱）。
        // 真实上报停止 10 分钟后模拟器自动恢复（演示数据自持）。
        snCategory.keySet().removeAll(telemetryService.recentlyExternallyReported(snCategory.keySet()));
        if (snCategory.isEmpty()) {
            return;
        }
        Map<String, String> snProtocol = loadSnProtocol();
        // 设备被删除/禁用后同步移除其引擎，避免脏状态残留
        engines.keySet().retainAll(snCategory.keySet());
        LocalDateTime now = LocalDateTime.now();
        for (Map.Entry<String, String> e : snCategory.entrySet()) {
            String sn = e.getKey();
            try {
                SimulatorCurveEngine engine = engines.computeIfAbsent(sn,
                        k -> new SimulatorCurveEngine(e.getValue(), intervalSeconds,
                                new Random(k.hashCode() * 31 + e.getValue().hashCode()),
                                loadCumulativeBase(k)));
                reportAll(sn, snProtocol.getOrDefault(sn, "mqtt"), engine.tick(now));
            } catch (Exception ex) {
                // 单设备失败不影响其余设备本轮上报
                log.warn("simulator tick failed, sn={}", sn, ex);
            }
        }
    }

    private void reportAll(String sn, String protocol, Map<String, BigDecimal> metrics) {
        if (mqttPublish && mqttOutboundChannel != null) {
            // 真实传输管道：按设备协议编码后经 MQTT 发布 energy/{sn}/telemetry
            if ("modbus".equalsIgnoreCase(protocol)) {
                publishModbus(sn, metrics);
            } else if ("iec104".equalsIgnoreCase(protocol)) {
                publishIec104(sn, metrics);
            } else {
                for (Map.Entry<String, BigDecimal> m : metrics.entrySet()) {
                    publishMqtt(sn, m.getKey(), m.getValue());
                }
            }
            return;
        }
        for (Map.Entry<String, BigDecimal> m : metrics.entrySet()) {
            TelemetryReportRequest req = new TelemetryReportRequest();
            req.setSn(sn);
            req.setMetric(m.getKey());
            req.setValue(m.getValue());
            // report 内部：未知 SN 抛 BusinessException（设备刚被删的竞态由上层 catch 兜住）
            telemetryService.reportFromSimulator(req);
        }
    }

    /** 经 MQTT 出站通道发布单指标遥测（JSON 与 MqttJsonCodec 语义一致） */
    private void publishMqtt(String sn, String metric, BigDecimal value) {
        try {
            Map<String, Object> node = new HashMap<>();
            node.put("sn", sn);
            node.put("metric", metric);
            node.put("value", value);
            node.put("ts", System.currentTimeMillis());
            // 回环自让位防护（TECH-DEBT 残余 370 行收口）：标记本帧来自模拟器，
            // 经 MQTT 回来后入站处理器据此走 simulator 源，不给自己写 600s 让位标记。
            node.put("_src", "sim");
            byte[] payload = objectMapper.writeValueAsBytes(node);
            mqttOutboundChannel.send(MessageBuilder.withPayload(payload)
                    .setHeader(MqttHeaders.TOPIC, "energy/" + sn + "/telemetry")
                    .build());
        } catch (Exception e) {
            log.warn("simulator mqtt publish failed, sn={}, metric={}", sn, metric, e);
        }
    }

    /**
     * 经 MQTT 发布 Modbus RTU 0x03 响应帧（真实网关语义：MQTT 承载二进制协议帧）。
     *
     * <p>帧布局与 ModbusRtuCodec.decode 一致：[从站01][0x03][字节数][寄存器大端...][CRC16 低在前]；
     * 寄存器按无映射占位表（40001 activePower / 40003 soc / 40005 temperature，scale=2），
     * 值从曲线引擎输出中就近取用，缺失补 0——演示数据保证校验与落库链路真实可跑。</p>
     */
    private void publishModbus(String sn, Map<String, BigDecimal> metrics) {
        try {
            BigDecimal power = metrics.getOrDefault("activePower", metrics.getOrDefault("chargingPower", BigDecimal.ZERO));
            BigDecimal soc = metrics.getOrDefault("soc", BigDecimal.ZERO);
            BigDecimal temp = metrics.getOrDefault("temperature", BigDecimal.ZERO);
            // 业务值 × 10^2 → 寄存器原值（uint16）
            int p = power.movePointRight(2).intValue();
            int s = soc.movePointRight(2).intValue();
            int t = temp.movePointRight(2).intValue();
            byte[] body = new byte[9];
            body[0] = 0x01;                       // 从站地址
            body[1] = 0x03;                       // 读保持寄存器响应
            body[2] = 0x06;                       // 6 字节寄存器数据
            body[3] = (byte) (p >> 8); body[4] = (byte) p;
            body[5] = (byte) (s >> 8); body[6] = (byte) s;
            body[7] = (byte) (t >> 8); body[8] = (byte) t;
            int crc = crc16(body);
            byte[] frame = new byte[11];
            System.arraycopy(body, 0, frame, 0, 9);
            frame[9] = (byte) (crc & 0xFF);
            frame[10] = (byte) (crc >> 8);
            mqttOutboundChannel.send(MessageBuilder.withPayload(frame)
                    .setHeader(MqttHeaders.TOPIC, "energy/" + sn + "/telemetry")
                    .build());
        } catch (Exception e) {
            log.warn("simulator modbus publish failed, sn={}", sn, e);
        }
    }

    /**
     * 经 MQTT 发布 IEC 60870-5-104 APDU 帧（I 帧承载 M_ME_NC 带时标短浮点遥测）。
     *
     * <p>与 Iec104Codec.decode 对称：0x68 + len + 控制域 4B + ASDU
     * [类型13][VSQ=2][COT 周期 06 00][公共地址 01 00] + 2×信息对象
     * [IOA 3B LSB][R32.IEEE_STD 4B 小端][CP56Time2a 7B]；IOA 1=pvPower、2=temperature
     * （逆变器品类曲线输出）。控制域发送序号按 SN 递增（避免固定序号被判重放），时标全零。</p>
     */
    private void publishIec104(String sn, Map<String, BigDecimal> metrics) {
        try {
            BigDecimal power = metrics.getOrDefault("pvPower", BigDecimal.ZERO);
            BigDecimal temp = metrics.getOrDefault("temperature", BigDecimal.ZERO);
            int seq = iec104Seq.computeIfAbsent(sn, k -> new AtomicInteger(0))
                    .getAndIncrement() & 0x7FFF;
            byte[] frame = buildIec104Frame(seq, power.floatValue(), temp.floatValue());
            mqttOutboundChannel.send(MessageBuilder.withPayload(frame)
                    .setHeader(MqttHeaders.TOPIC, "energy/" + sn + "/telemetry")
                    .build());
        } catch (Exception e) {
            log.warn("simulator iec104 publish failed, sn={}", sn, e);
        }
    }

    /**
     * 构造 IEC104 遥测 I 帧（纯函数，便于单测覆盖「模拟器产物 → codec 解码」闭环）。
     *
     * <p>与 {@link com.energy.iot.protocol.Iec104Codec#decode} 对称：
     * 0x68 + len + 控制域 4B（含 15bit 发送序号）+ ASDU
     * [类型13][VSQ=2][COT 周期][公共地址] + 2×[IOA 3B LSB][R32.IEEE_STD 4B 小端][CP56 7B 全零]。</p>
     */
    public static byte[] buildIec104Frame(int seq, float pvPower, float temperature) {
        byte[] asdu = new byte[ASDU_HEAD_104 + 2 * OBJECT_LEN_104];
        asdu[0] = 13;          // M_ME_NC 带时标短浮点遥测
        asdu[1] = 0x02;        // VSQ: 2 个信息对象（SQ=0）
        asdu[2] = 0x06; asdu[3] = 0x00;  // COT: 周期
        asdu[4] = 0x01; asdu[5] = 0x00;  // 公共地址
        int off = ASDU_HEAD_104;
        writeIoa(asdu, off, 1);
        writeFloatLe(asdu, off + 3, pvPower);
        off += OBJECT_LEN_104;
        writeIoa(asdu, off, 2);
        writeFloatLe(asdu, off + 3, temperature);
        byte[] frame = new byte[6 + asdu.length];
        frame[0] = 0x68;
        frame[1] = (byte) (4 + asdu.length);
        frame[2] = (byte) ((seq & 0x7F) << 1);
        frame[3] = (byte) ((seq >> 7) & 0xFF);
        frame[4] = 0x00; frame[5] = 0x00;
        System.arraycopy(asdu, 0, frame, 6, asdu.length);  // ASDU 必须随帧发出，否则接收端读到全零
        return frame;
    }

    /** IEC 104 ASDU 头长度（类型 + VSQ + COT 2B + 公共地址 2B） */
    private static final int ASDU_HEAD_104 = 6;
    /** IEC 104 信息对象长度（IOA 3B + float 4B + CP56Time2a 7B） */
    private static final int OBJECT_LEN_104 = 14;
    /** 每个 SN 独立的 IEC104 发送序号（15 bit 循环，避免重放拒绝） */
    private final Map<String, AtomicInteger> iec104Seq = new ConcurrentHashMap<>();

    /** IOA 3B LSB 在前（IEC 104 标准字节序） */
    private static void writeIoa(byte[] buf, int off, int ioa) {
        buf[off] = (byte) ioa;
        buf[off + 1] = (byte) (ioa >> 8);
        buf[off + 2] = (byte) (ioa >> 16);
    }

    /** float 4B 小端（LSB first，IEC 104 R32.IEEE_STD 标准字节序） */
    private static void writeFloatLe(byte[] buf, int off, float v) {
        int bits = Float.floatToIntBits(v);
        buf[off] = (byte) bits;
        buf[off + 1] = (byte) (bits >> 8);
        buf[off + 2] = (byte) (bits >> 16);
        buf[off + 3] = (byte) (bits >> 24);
    }

    /** Modbus CRC-16（多项式 0xA001 初值 0xFFFF），与 ModbusRtuCodec 一致 */
    private static int crc16(byte[] data) {
        int crc = 0xFFFF;
        for (byte b : data) {
            crc ^= b & 0xFF;
            for (int i = 0; i < 8; i++) {
                crc = (crc & 1) != 0 ? (crc >> 1) ^ 0xA001 : crc >> 1;
            }
        }
        return crc & 0xFFFF;
    }

    /** SN → 设备协议（设备表 protocol 字段；查不到默认 mqtt） */
    private Map<String, String> loadSnProtocol() {
        Map<String, String> out = new HashMap<>();
        for (DeviceInstance d : deviceInstanceMapper.selectList(
                new LambdaQueryWrapper<DeviceInstance>()
                        .isNotNull(DeviceInstance::getSn)
                        .isNotNull(DeviceInstance::getProtocol))) {
            out.put(d.getSn(), d.getProtocol());
        }
        return out;
    }

    /** 全量已注册设备 SN → 品类（设备/产品表都很小，每轮直查保持口径新鲜） */
    private Map<String, String> loadSnCategory() {
        Map<Long, String> categoryByProduct = new HashMap<>();
        for (ProductTemplate p : productTemplateMapper.selectList(null)) {
            categoryByProduct.put(p.getId(), p.getCategory());
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (DeviceInstance d : deviceInstanceMapper.selectList(
                new LambdaQueryWrapper<DeviceInstance>().isNotNull(DeviceInstance::getSn))) {
            String category = categoryByProduct.get(d.getProductId());
            if (category != null && SimulatorCurveEngine.CATEGORY_METRICS.containsKey(category)) {
                out.put(d.getSn(), category);
            }
        }
        return out;
    }

    /**
     * 读该设备累计指标的库中 MAX 作为起步值：importKwh（计费按读数差分）与
     * 充电桩 chargeKwh（Dashboard 取 MAX）为累计口径，模拟器重启后读数不回退；
     * PCS 充放电量为逐拍增量口径，不依赖此基值。
     */
    private Map<String, BigDecimal> loadCumulativeBase(String sn) {
        Map<String, BigDecimal> base = new HashMap<>();
        try {
            // importKwh 是真累计（取全历史 MAX）；充电桩 chargeKwh 是当日累计，
            // 只取今天的 MAX，否则重启后会把前一天的读数带进“今日充电量”
            jdbcTemplate.query(
                    "SELECT metric, MAX(value) AS max_value FROM device_telemetry"
                            + " WHERE device_sn = ? AND (metric = 'importKwh'"
                            + " OR (metric = 'chargeKwh' AND time >= CURRENT_DATE))"
                            + " GROUP BY metric",
                    rs -> {
                        BigDecimal v = rs.getBigDecimal("max_value");
                        if (v != null) {
                            base.put(rs.getString("metric"), v);
                        }
                    }, sn);
        } catch (Exception e) {
            log.warn("simulator cumulative base load failed, start from zero, sn={}", sn, e);
        }
        return base;
    }
}
