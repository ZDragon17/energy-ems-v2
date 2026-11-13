package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * IEC 60870-5-104 编解码器（完整子集，M2.1 后升级）：APCI 层（U/S/I 帧 +
 * 发送/接收序号校验）+ ASDU 常用全集 + CP56Time2a 时标解析。
 *
 * <p><b>APCI 帧类型</b>（控制域字节1：bit0=0 → I 帧；低 2 bit = 01 → S 帧、11 → U 帧）：
 * <ul>
 *   <li>I 帧：信息传输帧，携带 ASDU；发送序号 N(S) 15 bit = 控制域字节2 高8位 +
 *       字节1 的 bit1-7（低7位），见 {@link #readSendSeq}</li>
 *   <li>S 帧：确认帧（ACK 序号）</li>
 *   <li>U 帧：控制帧（TESTFR_ACTIVATE 0x43 / CONFIRM 0x83；
 *       STARTDT_ACTIVATE 0x07 / CONFIRM 0x0B；STOPDT_ACTIVATE 0x13 / CONFIRM 0x23）</li>
 * </ul>
 *
 * <p><b>ASDU 支持集</b>（类型标识 + 信息对象体）：
 * <ul>
 *   <li>类型 1 M_SP_NA_1 单点遥信（1B SCO）→ metric: 按 IOA 映射表</li>
 *   <li>类型 3 M_SP_NC_1 带变位原因遥信</li>
 *   <li>类型 5 M_DP_NA_1 双点遥信</li>
 *   <li>类型 11 M_ME_NA_1 归一化值遥测（NVA = 16bit signed / 32768，值域 [-1,1)）</li>
 *   <li>类型 13 M_ME_NC_1 带时标短浮点遥测（R32.IEEE_STD 4B 小端 + 7B CP56Time2a）</li>
 *   <li>类型 20 M_ME_BC_1 带时标缩放值遥测（SVA 16bit signed 整数 + 7B 时标）</li>
 *   <li>类型 31 M_FC_NA_1 累计值（4B 无符号）</li>
 *   <li>类型 33 M_FC_NC_1 带时标累计值</li>
 *   <li>类型 37 M_ST_NA_1 短状态信息（2B 品质位）</li>
 *   <li>遥控：类型 45 C_SC_NA 单点、46 C_SC_NC 带时标、47 C_DC_NA 双点、48 C_DC_NC、
 *       49 C_SE_NA 设定值归一化、50 C_SE_NC 设定值短浮点</li>
 * </ul>
 *
 * <p><b>IOA → 指标映射</b>（与模拟器/旧约定兼容，逆变器品类）：
 * 1=pvPower(kW)、2=temperature(℃)、3=activePower(kW)、4=soc(%)、5=voltage(V)、
 * 6=current(A)、7=importKwh(kWh)、8=exportKwh(kWh)、9=chargeKwh(kWh)。
 * 未知 IOA → 跳过该对象（不产脏帧）。
 *
 * <p><b>时标</b>：CP56Time2a 7B = ms(2B)+min(1B)+hour(1B)+day(1B)+month(1B)+year(1B)，
 * 解析为 {@link LocalDateTime}；时标零值（全 0）视为无效，回落 {@code LocalDateTime.now()}。</p>
 *
 * <p><b>会话状态</b>（{@link Iec104Session}）：MQTT 承载无连接，按 SN 维护逻辑会话：
 * 接收序号单调校验（重放拒绝/乱序告警仍解码）、发送序号循环递增、STARTDT/STOPDT
 * 激活标志。多实例部署下 EMQX 广播可能使同 SN 帧落到不同实例导致序号状态分裂——
 * MQTT 承载的固有限制，注释接受（单实例部署无影响）。</p>
 *
 * <p>帧经 MQTT 承载（energy/{sn}/telemetry 二进制 payload），与 Modbus RTU 同路。</p>
 */
@Slf4j
@Component
public class Iec104Codec implements ProtocolCodec {

    /** APDU 启动符 */
    private static final int START = 0x68;

    // ---------- U 帧控制码 ----------
    private static final int U_TESTFR_ACTIVATE = 0x43;
    private static final int U_TESTFR_CONFIRM = 0x83;
    private static final int U_STARTDT_ACTIVATE = 0x07;
    private static final int U_STARTDT_CONFIRM = 0x0B;
    private static final int U_STOPDT_ACTIVATE = 0x13;
    private static final int U_STOPDT_CONFIRM = 0x23;

    // ---------- ASDU 类型标识 ----------
    private static final int T_M_SP_NA_1 = 1;
    private static final int T_M_SP_NC_1 = 3;
    private static final int T_M_DP_NA_1 = 5;
    private static final int T_M_ME_NA_1 = 11;
    private static final int T_M_ME_NC_1 = 13;
    private static final int T_M_ME_BC_1 = 20;
    private static final int T_M_FC_NA_1 = 31;
    private static final int T_M_FC_NC_1 = 33;
    private static final int T_M_ST_NA_1 = 37;
    private static final int T_C_SC_NA_1 = 45;
    private static final int T_C_SC_NC_1 = 46;
    private static final int T_C_DC_NA_1 = 47;
    private static final int T_C_DC_NC_1 = 48;
    private static final int T_C_SE_NA_1 = 49;
    private static final int T_C_SE_NC_1 = 50;

    // ---------- COT ----------
    private static final int COT_PERIODIC = 0x06;   // 周期
    private static final int COT_SPONTANEOUS = 0x01; // 突发
    private static final int COT_RESET = 0x0A;       // 复位

    /** 单信息对象时标长度（CP56Time2a） */
    private static final int CP56_LEN = 7;
    /** ASDU 头长度：类型 + VSQ + COT 2B + 公共地址 2B */
    private static final int ASDU_HEAD = 6;

    /** IOA → 指标名（逆变器/储能品类约定，与模拟器编码一致） */
    private static final Map<Integer, String> IOA_METRIC = Map.of(
            1, "pvPower",
            2, "temperature",
            3, "activePower",
            4, "soc",
            5, "voltage",
            6, "current",
            7, "importKwh",
            8, "exportKwh",
            9, "chargeKwh"
    );

    /** SN → 逻辑会话（接收/发送序号 + 激活标志） */
    private final ConcurrentHashMap<String, Iec104Session> sessions = new ConcurrentHashMap<>();

    @Override
    public String protocolCode() {
        return "iec104";
    }

    @Override
    public String version() {
        return "1.1";
    }

    @Override
    public boolean validate(byte[] payload) {
        if (payload == null || payload.length < 6) {
            return false;
        }
        if ((payload[0] & 0xFF) != START) {
            return false;
        }
        int len = payload[1] & 0xFF;
        // 总长 = 1(0x68) + 1(len) + len(控制域4 + ASDU/控制域)
        return payload.length == len + 2;
    }

    /** 控制域首字节：bit0=0 → I 帧；低 2 bit = 01 → S 帧、11 → U 帧 */
    private static int frameKind(byte ctrl0) {
        if ((ctrl0 & 0x01) == 0) {
            return 'I';
        }
        if ((ctrl0 & 0x03) == 1) {
            return 'S';
        }
        return 'U';
    }

    /** I 帧发送序号 N(S)：控制域字节2 高8位 + 字节1 低7位（15 bit，标准布局） */
    private static int readSendSeq(byte[] apdu) {
        return (((apdu[3] & 0xFF) << 7) | ((apdu[2] & 0xFF) >> 1)) & 0x7FFF;
    }

    /** 遥控编码写入发送序号（15 bit 同布局，控制域字节1 bit0 恒 0 保持 I 帧） */
    private static void writeSendSeq(byte[] apdu, int seq) {
        seq &= 0x7FFF;
        apdu[2] = (byte) ((seq & 0x7F) << 1);
        apdu[3] = (byte) ((seq >> 7) & 0xFF);
        // 接收序号（控制域字节3/4）下行遥控恒 0，encode 已初始化
    }

    @Override
    public List<TelemetryFrame> decode(byte[] payload, DeviceContext ctx) {
        if (!validate(payload)) {
            throw new BusinessException(500, "iec104 报文不合法");
        }
        int kind = frameKind(payload[2]);
        if (kind == 'U') {
            return handleUFrame(payload, ctx);
        }
        if (kind == 'S') {
            // S 帧 = ACK：解码侧无需业务处理，返回空（序号确认由发送端管理）
            log.debug("iec104 S-frame received, sn={}", ctx.sn());
            return List.of();
        }
        return handleIFrame(payload, ctx);
    }

    /** U 帧：TESTFR / STARTDT / STOPDT 激活与确认 */
    private List<TelemetryFrame> handleUFrame(byte[] payload, DeviceContext ctx) {
        int ctrl0 = payload[2] & 0xFF;
        Iec104Session session = sessions.computeIfAbsent(ctx.sn(), Iec104Session::new);
        switch (ctrl0) {
            case U_TESTFR_ACTIVATE -> {
                // TESTFR 激活：回复 TESTFR_CONFIRM（MQTT 无回帧通道时仅记录）
                log.debug("iec104 TESTFR activate, sn={}", ctx.sn());
            }
            case U_TESTFR_CONFIRM -> log.debug("iec104 TESTFR confirm, sn={}", ctx.sn());
            case U_STARTDT_ACTIVATE -> {
                session.setActive(true);
                log.debug("iec104 STARTDT activate, sn={}", ctx.sn());
            }
            case U_STARTDT_CONFIRM -> log.debug("iec104 STARTDT confirm, sn={}", ctx.sn());
            case U_STOPDT_ACTIVATE -> {
                session.setActive(false);
                log.debug("iec104 STOPDT activate, sn={}", ctx.sn());
            }
            case U_STOPDT_CONFIRM -> log.debug("iec104 STOPDT confirm, sn={}", ctx.sn());
            default -> log.warn("iec104 unknown U-frame ctrl0=0x{:X}, sn={}", ctrl0, ctx.sn());
        }
        return List.of();
    }

    /** I 帧：序号校验 + ASDU 解码 */
    private List<TelemetryFrame> handleIFrame(byte[] payload, DeviceContext ctx) {
        int recvSeq = readSendSeq(payload);
        Iec104Session session = sessions.computeIfAbsent(ctx.sn(), Iec104Session::new);
        Iec104Session.RecvResult result = session.checkRecv(recvSeq);
        if (result == Iec104Session.RecvResult.REPLAY) {
            log.warn("iec104 replayed frame rejected, sn={} seq={}", ctx.sn(), recvSeq);
            return List.of();
        }
        if (result == Iec104Session.RecvResult.OUT_OF_ORDER) {
            log.warn("iec104 out-of-order frame, sn={} seq={}", ctx.sn(), recvSeq);
        }
        int len = payload[1] & 0xFF;
        int asduStart = 6;
        if (len < ASDU_HEAD) {
            return List.of();
        }
        int type = payload[asduStart] & 0xFF;
        return decodeAsdu(payload, type, asduStart, len, ctx);
    }

    private List<TelemetryFrame> decodeAsdu(byte[] payload, int type, int asduStart, int len, DeviceContext ctx) {
        int vsq = payload[asduStart + 1] & 0xFF;
        int count = vsq & 0x7F;
        if ((vsq & 0x80) != 0) {
            // SQ=1 连续寻址：IOA 只在首对象出现，后续递增
            return decodeConsecutive(payload, type, asduStart, count, len, ctx);
        }
        if (count <= 0 || count > 64) {
            log.warn("iec104 invalid VSQ count={}, sn={}", count, ctx.sn());
            return List.of();
        }
        List<TelemetryFrame> frames = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int off = asduStart + ASDU_HEAD + i * objectLen(type);
            if (off + objectLen(type) > payload.length) {
                return List.of();
            }
            decodeObject(payload, type, off, frames, ctx);
        }
        return frames;
    }

    /** SQ=1 连续寻址：首对象带 IOA，后续 IOA 自增 */
    private List<TelemetryFrame> decodeConsecutive(byte[] payload, int type, int asduStart,
                                                   int count, int len, DeviceContext ctx) {
        int baseOff = asduStart + ASDU_HEAD;
        if (baseOff + objectLen(type) > payload.length) {
            return List.of();
        }
        int firstIoa = readIoa(payload, baseOff);
        List<TelemetryFrame> frames = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int ioa = firstIoa + i;
            int off = baseOff + i * objectLen(type);
            if (off + objectLen(type) > payload.length) {
                break;
            }
            decodeObjectAtIoa(payload, type, off, ioa, frames, ctx);
        }
        return frames;
    }

    /** 按对象内 IOA 字段解码 */
    private void decodeObject(byte[] payload, int type, int off, List<TelemetryFrame> frames, DeviceContext ctx) {
        int ioa = readIoa(payload, off);
        decodeObjectAtIoa(payload, type, off, ioa, frames, ctx);
    }

    private void decodeObjectAtIoa(byte[] payload, int type, int off, int ioa,
                                   List<TelemetryFrame> frames, DeviceContext ctx) {
        String metric = IOA_METRIC.get(ioa);
        if (metric == null) {
            // 未知 IOA：跳过（不产脏帧）
            return;
        }
        BigDecimal value;
        switch (type) {
            case T_M_SP_NA_1, T_M_SP_NC_1 -> {
                // 单点遥信：SCO bit0 = 状态（0/1）
                int sco = payload[off + 3] & 0xFF;
                value = BigDecimal.valueOf(sco & 1);
            }
            case T_M_DP_NA_1 -> {
                // 双点遥信：bit0-1 = 状态（0/1/2/3）
                int sco = payload[off + 3] & 0xFF;
                value = BigDecimal.valueOf((sco & 3) == 2 ? 0 : 1);
            }
            case T_M_ME_NA_1 -> {
                // 归一化值 NVA：16-bit signed / 32768，值域 [-1, 1)
                int norm = (payload[off + 3] & 0xFF) | ((payload[off + 4] & 0xFF) << 8);
                int signed = (norm & 0x8000) != 0 ? norm - 0x10000 : norm;
                value = BigDecimal.valueOf(signed)
                        .divide(BigDecimal.valueOf(32768), 8, java.math.RoundingMode.HALF_UP)
                        .stripTrailingZeros();
            }
            case T_M_ME_NC_1 -> {
                // 带时标短浮点：R32.IEEE_STD 4B 小端（LSB first）+ 7B CP56
                int bits = (payload[off + 3] & 0xFF)
                        | ((payload[off + 4] & 0xFF) << 8)
                        | ((payload[off + 5] & 0xFF) << 16)
                        | ((payload[off + 6] & 0xFF) << 24);
                value = BigDecimal.valueOf(Float.intBitsToFloat(bits));
                LocalDateTime ts = readCp56(payload, off + 7);
                frames.add(new TelemetryFrame(ctx.sn(), metric, value, ts));
                return;
            }
            case T_M_ME_BC_1 -> {
                // 缩放值 SVA：16-bit signed 整数（单位由系统约定，标准无内建缩放）
                int scaled = (payload[off + 3] & 0xFF) | ((payload[off + 4] & 0xFF) << 8);
                int signed = (scaled & 0x8000) != 0 ? scaled - 0x10000 : scaled;
                value = BigDecimal.valueOf(signed);
                LocalDateTime ts = readCp56(payload, off + 5);
                frames.add(new TelemetryFrame(ctx.sn(), metric, value, ts));
                return;
            }
            case T_M_FC_NA_1 -> {
                // 累计值：4B 无符号（kWh）
                int acc = (payload[off + 3] & 0xFF)
                        | ((payload[off + 4] & 0xFF) << 8)
                        | ((payload[off + 5] & 0xFF) << 16)
                        | ((payload[off + 6] & 0xFF) << 24);
                value = BigDecimal.valueOf(acc & 0x7FFFFFFF);
            }
            case T_M_FC_NC_1 -> {
                int acc = (payload[off + 3] & 0xFF)
                        | ((payload[off + 4] & 0xFF) << 8)
                        | ((payload[off + 5] & 0xFF) << 16)
                        | ((payload[off + 6] & 0xFF) << 24);
                value = BigDecimal.valueOf(acc & 0x7FFFFFFF);
                LocalDateTime ts = readCp56(payload, off + 7);
                frames.add(new TelemetryFrame(ctx.sn(), metric, value, ts));
                return;
            }
            case T_M_ST_NA_1 -> {
                // 短状态：2B 品质（0/1 简化）
                int st = (payload[off + 3] & 0xFF) | ((payload[off + 4] & 0xFF) << 8);
                value = BigDecimal.valueOf((st & 1));
            }
            default -> {
                // 遥控确认/其他类型：上行忽略
                return;
            }
        }
        // 无时标类型：回落解码时刻
        frames.add(new TelemetryFrame(ctx.sn(), metric, value, LocalDateTime.now()));
    }

    /** CP56Time2a 7B：ms(2B) + min + hour + day + month + year */
    private static LocalDateTime readCp56(byte[] payload, int off) {
        boolean allZero = true;
        for (int i = 0; i < CP56_LEN; i++) {
            if (payload[off + i] != 0) {
                allZero = false;
                break;
            }
        }
        if (allZero) {
            return LocalDateTime.now();
        }
        int ms = (payload[off] & 0xFF) | ((payload[off + 1] & 0xFF) << 8);
        int minute = payload[off + 2] & 0xFF;
        int hour = payload[off + 3] & 0xFF;
        int day = payload[off + 4] & 0xFF;
        int month = payload[off + 5] & 0xFF;
        int year = (payload[off + 6] & 0xFF) + 2000; // CP56 年份 0-99 → 2000+
        try {
            return LocalDateTime.of(year, month, day, hour, minute)
                    .withNano(ms * 1_000_000);
        } catch (Exception e) {
            return LocalDateTime.now();
        }
    }

    /** IOA 3B LSB 在前 */
    private static int readIoa(byte[] payload, int off) {
        return (payload[off] & 0xFF)
                | ((payload[off + 1] & 0xFF) << 8)
                | ((payload[off + 2] & 0xFF) << 16);
    }

    /** 单对象长度（按类型） */
    private static int objectLen(int type) {
        return switch (type) {
            case T_M_SP_NA_1, T_M_SP_NC_1, T_M_DP_NA_1 -> 4;   // IOA3 + SCO1
            case T_M_ME_NA_1 -> 6;                              // IOA3 + 2B + 1B 品质
            case T_M_ME_NC_1, T_M_FC_NC_1 -> 14;                // IOA3 + 4B + 7B CP56
            case T_M_ME_BC_1 -> 12;                             // IOA3 + 2B + 7B CP56
            case T_M_FC_NA_1 -> 7;                              // IOA3 + 4B
            case T_M_ST_NA_1 -> 5;                              // IOA3 + 2B
            default -> 4;
        };
    }

    @Override
    public byte[] encode(CommandFrame cmd) {
        String sn = cmd.sn();
        Iec104Session session = sessions.computeIfAbsent(sn, Iec104Session::new);
        int seq = session.nextSendSeq();
        Map<String, Object> params = cmd.params();
        int ioa = params != null && params.get("ioa") instanceof Number n
                ? n.intValue() : 1;
        String function = cmd.functionCode();
        int type = switch (function) {
            case "onOff" -> T_C_SC_NA_1;
            case "setValue" -> T_C_SE_NA_1;
            default -> throw new com.energy.common.exception.BusinessException(
                    400, "不支持的 iec104 遥控类型: " + function);
        };

        // ASDU：类型 + VSQ=1 + COT 激活 06 00 + 公共地址 01 00 + IOA 3B + 数据
        // C_SC_NA 单点命令：IOA(3) + SCO(1) = 4B
        // C_SE_NA 设定值命令（标准）：IOA(3) + NVA(2 小端) + QOS(1) = 6B
        byte[] asdu = new byte[ASDU_HEAD + (type == T_C_SE_NA_1 ? 6 : 4)];
        asdu[0] = (byte) type;
        asdu[1] = 0x01; // VSQ: 1 对象
        asdu[2] = 0x06; asdu[3] = 0x00; // COT: 激活
        asdu[4] = 0x01; asdu[5] = 0x00; // 公共地址
        writeIoa(asdu, ASDU_HEAD, ioa);
        if (type == T_C_SE_NA_1) {
            int value = params != null && params.get("value") instanceof Number n
                    ? (n.intValue() & 0xFFFF) : 0;
            asdu[ASDU_HEAD + 3] = (byte) (value & 0xFF);
            asdu[ASDU_HEAD + 4] = (byte) ((value >> 8) & 0xFF);
            // asdu[ASDU_HEAD + 5] = QOS，0 表示默认品质
        } else {
            asdu[ASDU_HEAD + 3] = (byte) (params != null && Boolean.TRUE.equals(params.get("on"))
                    ? 0x01 : 0x00); // SCO 单点
        }

        byte[] apdu = new byte[6 + asdu.length];
        apdu[0] = (byte) START;
        apdu[1] = (byte) (4 + asdu.length);
        // I 帧控制域：N(S) 由 writeSendSeq 写入 apdu[2..3]；N(R) 恒 0
        // （平台不累计确认从站 I 帧，下行命令不依赖 N(R)）
        apdu[4] = 0x00; apdu[5] = 0x00;
        writeSendSeq(apdu, seq);
        System.arraycopy(asdu, 0, apdu, 6, asdu.length);
        return apdu;
    }

    private static void writeIoa(byte[] buf, int off, int ioa) {
        buf[off] = (byte) ioa;
        buf[off + 1] = (byte) (ioa >> 8);
        buf[off + 2] = (byte) (ioa >> 16);
    }
}
