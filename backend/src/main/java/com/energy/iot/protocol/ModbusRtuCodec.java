package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Modbus RTU 编解码器（M2.1/M2.2）：标准帧 [地址(1B)][功能码(1B)][数据(NB)][CRC(2B低在前)]。
 *
 * <p>相对旧 ModbusProtocolDecoder 的修正：CRC 校验前置（校验失败丢弃，
 * 不做任何业务处理）；多寄存器响应帧拆多帧遥测；SN 由 DeviceContext 提供，
 * 不再伪造空 sn。寄存器映射（M2.2）：有产品物模型寄存器映射（thing_register_map）
 * 时按映射取指标名与缩放，无映射回落内置占位表（老设备零影响）。</p>
 *
 * <p><b>帧字布局约定</b>：一帧响应内的寄存器字按映射顺序、按各指标值尺寸
 * <b>紧凑排列</b>——32 位指标连续消费 2 个字，16 位指标消费 1 个字，字与字之间
 * 不留填充。映射表仍按「每指标占 2 寄存器」编址（指标 n 的地址 = 起点 + n×2），
 * 16 位指标的第 2 个寄存器视为不传输的填充位。<b>若设备在帧内为 16 位指标
 * 也回传填充字，本解码会错位</b>，属已知约定：接入此类设备须在映射表按
 * 紧凑布局重新编址，或拆分成单指标帧。</p>
 */
@Component
@RequiredArgsConstructor
public class ModbusRtuCodec implements ProtocolCodec {

    /** 无物模型映射时的寄存器地址 → 指标名（占位映射，帧起点固定 40001） */
    private static final Map<Integer, String> REGISTER_METRIC = Map.of(
            40001, "activePower",
            40003, "soc",
            40005, "temperature"
    );

    /** 4xxxx 保持寄存器编号基址：40001 即 PDU 地址 0 */
    private static final int HOLDING_ADDR_BASE = 40001;

    /** 4xxxx 保持寄存器段上限：40001..49999 对应 PDU 0..9998 */
    private static final int HOLDING_ADDR_MAX = 49999;

    /** 占位映射的缩放系数（协议值 × 10^-2 = 业务值） */
    private static final int DEFAULT_SCALE = 2;

    /** 每指标占用的寄存器数（2 寄存器 = 32 位值） */
    private static final int REGISTERS_PER_METRIC = 2;

    private final com.energy.device.thingmodel.RegisterMapCache registerMapCache;

    @Override
    public String protocolCode() {
        return "modbus";
    }

    @Override
    public boolean validate(byte[] payload) {
        // 最小帧：地址+功能码+CRC = 5B；CRC 尾 2 字节低在前
        return payload != null && payload.length >= 5 && checkCrc(payload);
    }

    @Override
    public List<TelemetryFrame> decode(byte[] payload, DeviceContext ctx) {
        if (!validate(payload)) {
            throw new BusinessException(500, "Modbus CRC 校验失败");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int slave = buf.get() & 0xFF;
        int function = buf.get() & 0xFF;
        // 功能码 0x03 读保持寄存器响应：[字节数(1B)][寄存器值...（大端 2B/个）]
        if (function != 0x03) {
            throw new BusinessException(500, "不支持的 Modbus 功能码: 0x" + Integer.toHexString(function));
        }
        int byteCount = buf.get() & 0xFF;
        int registerCount = byteCount / 2;
        if (payload.length < 3 + byteCount + 2) {
            throw new BusinessException(500, "Modbus 帧声明长度与实际载荷不一致");
        }
        // 从站地址映射占位：地址 1 → ctx.sn（单设备一帧的场景）；多从站网关后续扩展
        String sn = ctx.sn() != null && !ctx.sn().isEmpty() ? ctx.sn() : "modbus-" + slave;
        List<com.energy.device.thingmodel.RegisterMapCache.RegisterDef> defs =
                registerMapCache.byProduct(ctx.productId());
        // 有映射时帧起点 = 最小映射地址（网关按块读取），否则固定 40001
        int baseAddr = defs.isEmpty() ? 40001
                : defs.stream().mapToInt(com.energy.device.thingmodel.RegisterMapCache.RegisterDef::registerAddr)
                        .min().orElse(40001);
        // 重复地址容错：thing_register_map 无 register_addr 唯一约束，存量/直插的重复地址
        // 行若不设 merge 会让该产品所有帧解码崩溃（应用层 saveRegisterMap 已拒新增重复）
        Map<Integer, com.energy.device.thingmodel.RegisterMapCache.RegisterDef> byAddr = defs.stream()
                .collect(java.util.stream.Collectors.toMap(
                        com.energy.device.thingmodel.RegisterMapCache.RegisterDef::registerAddr, d -> d, (a, b) -> b));
        // 按指标遍历（地址 = 起点 + 指标序号 × 2，与映射表「每指标占 2 寄存器」布局一致）；
        // 每指标消费的字数由 registerType 决定：32 位类型读 2 寄存器，
        // 16 位有符号按补码解码——修复此前「步进 2 却只读 1 个无符号 16 位」的错位解码
        List<TelemetryFrame> frames = new ArrayList<>(registerCount);
        int word = 0;
        int metricIndex = 0;
        while (word < registerCount) {
            int register = baseAddr + metricIndex * REGISTERS_PER_METRIC;
            var def = byAddr.get(register);
            String metric = def == null ? REGISTER_METRIC.getOrDefault(register, "register_" + register)
                    : def.metric();
            int scale = def == null ? DEFAULT_SCALE : def.scale();
            String type = def == null ? "uint16" : def.registerType();
            int words = wordsOf(type);
            if (word + words > registerCount) {
                break; // 帧内剩余字数不足一个完整指标，防越界错读
            }
            frames.add(new TelemetryFrame(sn, metric, readValue(buf, type, scale), LocalDateTime.now()));
            word += words;
            metricIndex++;
        }
        return frames;
    }

    /** 指标占用寄存器数：32 位类型（int32/uint32/float32）占 2，其余 1 */
    private static int wordsOf(String registerType) {
        return switch (registerType == null ? "" : registerType.toLowerCase()) {
            case "int32", "uint32", "float32" -> 2;
            default -> 1;
        };
    }

    /**
     * 按 registerType 解码并应用缩放（协议值 × 10^-scale = 业务值）。
     *
     * <p>legacy 的 holding/input（及未标注类型）按无符号 16 位，与既有映射行为兼容。</p>
     */
    private static BigDecimal readValue(ByteBuffer buf, String registerType, int scale) {
        return switch (registerType == null ? "" : registerType.toLowerCase()) {
            case "int16" -> BigDecimal.valueOf(buf.getShort()).movePointLeft(scale);
            case "int32" -> BigDecimal.valueOf(buf.getInt()).movePointLeft(scale);
            case "uint32" -> BigDecimal.valueOf(buf.getInt() & 0xFFFFFFFFL).movePointLeft(scale);
            case "float32" -> BigDecimal.valueOf(buf.getFloat()).movePointLeft(scale);
            // uint16 / holding / input / 未知类型：无符号 16 位
            default -> BigDecimal.valueOf(buf.getShort() & 0xFFFF).movePointLeft(scale);
        };
    }

    @Override
    public byte[] encode(CommandFrame cmd) {
        // 写单寄存器 0x06 帧 [地址][0x06][寄存器高][寄存器低][值高][值低][CRC]
        // 安全基线：无映射/映射多义/不支持类型/非零 scale/缺值或非法值一律在编码前
        // 显式拒绝（BusinessException 400）——不再回落占位 40001、不再缺参补 0。
        // encode 失败发生在 DeviceCommandService 落命令日志之前，拒绝即零副作用。
        // 当前支持范围：scale=0 且 registerType 为 uint16/holding 的单寄存器写；
        // int16/int32/uint32/float32（多寄存器）、input（只读区）、未知类型均不支持；
        // 映射表无从站号/字节序字段，从站固定 1、不外推设备协议，字节序无从谈起。
        // 上行 decode 的 scale/32 位行为保持不变（读写契约不对称是已知限制，
        // 扩展下行需先与设备厂商确认工程值语义，见 DEVICE-FIX-PLAN 批次 B）。
        List<com.energy.device.thingmodel.RegisterMapCache.RegisterDef> matched =
                registerMapCache.byProduct(cmd.productId()).stream()
                        .filter(d -> d.metric() != null && d.metric().equals(cmd.functionCode()))
                        .toList();
        if (matched.isEmpty()) {
            throw new BusinessException(400, "Modbus 下发无功能映射，拒绝编码: " + cmd.functionCode());
        }
        if (matched.size() > 1) {
            throw new BusinessException(400, "Modbus 功能映射多义（同指标多行映射），拒绝编码: " + cmd.functionCode());
        }
        var def = matched.get(0);
        if (def.scale() != 0) {
            throw new BusinessException(400, "Modbus 下发仅支持 scale=0 映射，当前 scale="
                    + def.scale() + ": " + cmd.functionCode());
        }
        String type = def.registerType() == null ? "" : def.registerType().trim().toLowerCase();
        if (!"uint16".equals(type) && !"holding".equals(type)) {
            throw new BusinessException(400, "Modbus 下发仅支持 uint16/holding 单寄存器映射，当前类型: "
                    + type + ": " + cmd.functionCode());
        }
        int addr = toPduAddress(def.registerAddr());
        long value = resolveWriteValue(cmd.params(), cmd.functionCode());
        // 值域守卫：写单寄存器只有 16 位，70000 会被截成 4464、-1 截成 0xFFFF
        // 直写物理设备——控制面错误值必须显式拒绝而非截断
        if (value < 0 || value > 0xFFFF) {
            throw new BusinessException(400, "Modbus 写寄存器值超出 0..65535: " + value);
        }
        byte[] body = new byte[6];
        body[0] = 1;
        body[1] = 0x06;
        body[2] = (byte) (addr >> 8);
        body[3] = (byte) (addr & 0xFF);
        body[4] = (byte) (value >> 8);
        body[5] = (byte) value;
        byte[] frame = new byte[8];
        System.arraycopy(body, 0, frame, 0, 6);
        int crc = crc16(body);
        frame[6] = (byte) (crc & 0xFF);
        frame[7] = (byte) (crc >> 8);
        return frame;
    }

    /**
     * 解析写值参数：value 为主、power 为兼容别名。必须显式给出合法整数——漏参
     * 不再补 0（向物理寄存器写 0 是真实控制动作，如「重启」误配成写 0）；两字段
     * 同时给出且数值不一致即视为矛盾请求拒绝。
     */
    private static long resolveWriteValue(Map<String, Object> params, String functionCode) {
        Object primary = params == null ? null : params.get("value");
        Object alias = params == null ? null : params.get("power");
        if (primary == null && alias == null) {
            throw new BusinessException(400, "Modbus 下发缺少 value/power 参数: " + functionCode);
        }
        long value = parseWriteValue(primary != null ? primary : alias, functionCode);
        if (primary != null && alias != null && parseWriteValue(alias, functionCode) != value) {
            throw new BusinessException(400, "Modbus 下发 value/power 参数矛盾: " + primary + " / " + alias);
        }
        return value;
    }

    /**
     * 写值必须是显式整数（Integer/Long/整数字符串）；小数、非数值文本一律拒绝，
     * 不静默取整、不回退解析。显式 0 是合法值。
     */
    private static long parseWriteValue(Object raw, String functionCode) {
        if (raw instanceof Integer i) {
            return i;
        }
        if (raw instanceof Long l) {
            return l;
        }
        String s = String.valueOf(raw).trim();
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new BusinessException(400, "Modbus 下发 value/power 必须是整数: " + raw
                    + " (" + functionCode + ")");
        }
    }

    /**
     * 4xxxx 保持寄存器编号 → 线上 PDU 地址（0 基址）。
     *
     * <p>寄存器映射表按 Modbus 惯例以 4xxxx 编号登记（40001 起，见 thing_register_map
     * 的 register_addr 注释与前端的寄存器地址输入），但 PDU 只携带 0 基址地址：
     * 标准语义下 40001 → 0x0000、40003 → 0x0002。若映射行本身已是 0 基址
     * （不在 4xxxx 段内）则原样使用。换算结果必须落在 0..65535，越界直接拒绝，
     * 避免把错误地址静默写到设备上。</p>
     */
    private static int toPduAddress(int addr) {
        int pdu = addr >= HOLDING_ADDR_BASE && addr <= HOLDING_ADDR_MAX ? addr - HOLDING_ADDR_BASE : addr;
        if (pdu < 0 || pdu > 0xFFFF) {
            throw new BusinessException(500, "Modbus 寄存器地址越界: " + addr);
        }
        return pdu;
    }

    /**
     * Modbus CRC-16（多项式 0xA001 初值 0xFFFF）。
     */
    private int crc16(byte[] data) {
        int crc = 0xFFFF;
        for (byte b : data) {
            crc ^= b & 0xFF;
            for (int i = 0; i < 8; i++) {
                crc = (crc & 1) != 0 ? (crc >> 1) ^ 0xA001 : crc >> 1;
            }
        }
        return crc & 0xFFFF;
    }

    private boolean checkCrc(byte[] payload) {
        int len = payload.length;
        byte[] body = new byte[len - 2];
        System.arraycopy(payload, 0, body, 0, len - 2);
        int expected = crc16(body);
        int actual = (payload[len - 2] & 0xFF) | ((payload[len - 1] & 0xFF) << 8);
        return expected == actual;
    }
}
