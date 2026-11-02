package com.energy.iot.simulator;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.device.service.TelemetryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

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
                reportAll(sn, engine.tick(now));
            } catch (Exception ex) {
                // 单设备失败不影响其余设备本轮上报
                log.warn("simulator tick failed, sn={}", sn, ex);
            }
        }
    }

    private void reportAll(String sn, Map<String, BigDecimal> metrics) {
        for (Map.Entry<String, BigDecimal> m : metrics.entrySet()) {
            TelemetryReportRequest req = new TelemetryReportRequest();
            req.setSn(sn);
            req.setMetric(m.getKey());
            req.setValue(m.getValue());
            // report 内部：未知 SN 抛 BusinessException（设备刚被删的竞态由上层 catch 兜住）
            telemetryService.report(req);
        }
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
