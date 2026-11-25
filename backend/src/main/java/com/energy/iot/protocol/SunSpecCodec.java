package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;
import com.energy.device.thingmodel.SunSpecPointMapCache;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.regex.Pattern;

/**
 * SunSpec 原生解码器：按官方 [ID][L] 模型链自发现，按运行时 sunssf 换算工程值。
 *
 * <p>与方案 A（网关侧解析）的区别：本解码器直接吃设备/网关上报的 Modbus RTU
 * FC03 二进制响应帧，自己遍历模型链、识别已知模型、跳过未知模型、读取 scale
 * factor 寄存器——后端不再依赖网关预先换算。</p>
 *
 * <p>RTU 响应帧不带起始地址，故起始地址必须由传输层写入
 * {@link DeviceContext#frameStart()}（topic {@code energy/{sn}/telemetry/{start}}），
 * 缺失即 fail-closed。模型声明 L 与官方定义不符、SF 越界、点位不存在一律拒绝，
 * 绝不猜测——猜错的代价是金额/告警基于错误遥测计算。</p>
 *
 * <p>模型定义来自 {@link SunSpecModelCatalog}（官方 JSON），产品 → metric 映射
 * 来自 {@link SunSpecPointMapCache}，未配置时回落内置默认映射。</p>
 */
@Component
@RequiredArgsConstructor
public class SunSpecCodec implements ProtocolCodec {

    public static final String PROTOCOL_CODE = "sunspec";

    /** Modbus 规范 §6.3 单次 FC03 读取上限 */
    private static final int MAX_REGISTERS = 125;
    private static final int END_MODEL_ID = 0xFFFF;
    private static final Pattern METRIC_PATTERN = Pattern.compile("[A-Za-z0-9_.]+");

    private record Mapping(String pointName, String metric, int unitScale) {
    }

    /** 产品未配置映射表时的默认映射（与方案 A 网关一致） */
    private static final Map<Integer, List<Mapping>> BUILTIN = Map.of(
            103, List.of(
                    new Mapping("W", "activePower", 0),
                    new Mapping("Hz", "gridFrequency", 0),
                    new Mapping("TmpSnk", "innerTemp", 0),
                    new Mapping("St", "deviceStatus", 0),
                    new Mapping("DCW", "dcPower", 0),
                    new Mapping("WH", "totalYield", -3)),  // Wh → kWh
            203, List.of(
                    new Mapping("W", "gridPower", 0)));

    private final SunSpecModelCatalog catalog;
    private final SunSpecPointMapCache pointMapCache;

    @Override
    public String protocolCode() {
        return PROTOCOL_CODE;
    }

    @Override
    public String version() {
        return "sunspec-modbus-v1";
    }

    @Override
    public boolean validate(byte[] payload) {
        if (payload == null || payload.length < 5) {
            return false;
        }
        if ((payload[1] & 0xFF) != 0x03) {
            return false;
        }
        int declared = payload[2] & 0xFF;
        if (declared % 2 != 0 || payload.length != 3 + declared + 2) {
            return false;
        }
        return crc16(payload, payload.length - 2)
                == ((payload[payload.length - 2] & 0xFF) | ((payload[payload.length - 1] & 0xFF) << 8));
    }

    @Override
    public List<TelemetryFrame> decode(byte[] payload, DeviceContext ctx) {
        // 异常响应（FC | 0x80）单独识别，避免误报"不支持的功能码"
        if (payload != null && payload.length >= 3 && (payload[1] & 0x80) != 0) {
            throw new BusinessException(500, "SunSpec Modbus 异常响应 0x"
                    + Integer.toHexString(payload[2] & 0xFF) + "，拒绝解码");
        }
        if (!validate(payload)) {
            throw new BusinessException(500, "SunSpec 帧校验失败（CRC/长度/功能码）");
        }
        int registerCount = (payload[2] & 0xFF) / 2;
        if (registerCount == 0 || registerCount > MAX_REGISTERS) {
            throw new BusinessException(500, "SunSpec FC03 寄存器数超出 1.."
                    + MAX_REGISTERS + ": " + registerCount);
        }
        Integer start = ctx.frameStart();
        if (start == null || start < 0 || start + registerCount > 0xFFFF) {
            throw new BusinessException(500, "SunSpec 帧缺少合法起始寄存器地址"
                    + "（须由网关在 topic 第四段携带 start）——拒绝猜测地址");
        }
        String sn = ctx.sn() != null && !ctx.sn().isEmpty() ? ctx.sn() : "sunspec-1";

        // 帧内寄存器按绝对地址连续排列；index 相对 frameStart，映射时统一减帧起点。
        IntFunction<Integer> word = index -> {
            if (index < 0 || index >= registerCount) {
                throw new BusinessException(500, "SunSpec 寄存器索引越界: " + index);
            }
            return ((payload[3 + index * 2] & 0xFF) << 8) | (payload[4 + index * 2] & 0xFF);
        };

        List<SunSpecPointMapCache.PointMapDef> configured = pointMapCache.byProduct(ctx.productId());
        List<TelemetryFrame> frames = new ArrayList<>();
        int offset = 0;
        while (true) {
            int modelId = word.apply(offset);
            int declaredLength = word.apply(offset + 1);
            if (modelId == END_MODEL_ID) {
                if (declaredLength != 0) {
                    throw new BusinessException(500, "SunSpec End Model 的 L 必须为 0，实际 " + declaredLength);
                }
                break;
            }
            if (declaredLength <= 0 || offset + 2 + declaredLength > registerCount) {
                throw new BusinessException(500, "SunSpec 模型 " + modelId
                        + " 声明长度非法或超出帧范围: L=" + declaredLength);
            }
            SunSpecModelCatalog.ModelDef def = catalog.get(modelId);
            if (def == null) {
                // 前向兼容：未知模型按 L 跳过，不解码也不报错
                offset += 2 + declaredLength;
                continue;
            }
            if (def.length() != declaredLength) {
                throw new BusinessException(500, "SunSpec 模型 " + modelId
                        + " 声明 L=" + declaredLength + "，官方定义 L=" + def.length()
                        + "——拒绝按不匹配的定义解析");
            }
            for (Mapping mapping : mappingsFor(modelId, configured)) {
                SunSpecModelCatalog.PointDef point;
                try {
                    point = def.point(mapping.pointName());
                } catch (IllegalArgumentException e) {
                    throw new BusinessException(500, e.getMessage());
                }
                BigDecimal value = readRaw(word, offset + point.offset(), point.type(), point.size());
                if (point.sf() != null) {
                    SunSpecModelCatalog.PointDef sfPoint = def.point(point.sf());
                    if (!"sunssf".equalsIgnoreCase(sfPoint.type())) {
                        throw new BusinessException(500, "SunSpec 点位 " + point.name()
                                + " 的 sf=" + point.sf() + " 不是 sunssf 类型");
                    }
                    int sf = readRaw(word, offset + sfPoint.offset(), sfPoint.type(),
                            sfPoint.size()).intValueExact();
                    if (sf < -10 || sf > 10) {
                        throw new BusinessException(500, "SunSpec scale factor 异常: "
                                + point.sf() + "=" + sf + "，拒绝换算");
                    }
                    value = value.scaleByPowerOfTen(sf);
                }
                value = value.scaleByPowerOfTen(mapping.unitScale());
                if (!METRIC_PATTERN.matcher(mapping.metric()).matches()) {
                    throw new BusinessException(500, "SunSpec metric 非法: " + mapping.metric());
                }
                frames.add(new TelemetryFrame(sn, mapping.metric(), value, LocalDateTime.now()));
            }
            offset += 2 + declaredLength;
        }
        return frames;
    }

    /** 产品显式配置优先；未配置的模型回落内置默认映射。 */
    private static List<Mapping> mappingsFor(int modelId,
                                             List<SunSpecPointMapCache.PointMapDef> configured) {
        List<Mapping> custom = configured.stream()
                .filter(d -> d.modelId() == modelId)
                .map(d -> new Mapping(d.pointName(), d.metric(), d.unitScale()))
                .toList();
        return custom.isEmpty() ? BUILTIN.getOrDefault(modelId, List.of()) : custom;
    }

    /** 按官方类型取原始值（大端，32 位高字在前）。 */
    private static BigDecimal readRaw(IntFunction<Integer> word, int offset, String type, int size) {
        int w0 = word.apply(offset);
        String t = type == null ? "" : type.toLowerCase();
        return switch (t) {
            case "int16", "sunssf" -> BigDecimal.valueOf((short) w0);
            case "uint16", "enum16" -> BigDecimal.valueOf(w0 & 0xFFFF);
            case "int32" -> {
                long v = u32(word, offset);
                if (v >= 0x80000000L) {
                    v -= 0x100000000L;
                }
                yield BigDecimal.valueOf(v);
            }
            case "uint32", "acc32", "bitfield32" -> BigDecimal.valueOf(u32(word, offset));
            case "float32" -> BigDecimal.valueOf(
                    Float.intBitsToFloat((int) u32(word, offset)));
            default -> throw new BusinessException(500, "未支持的 SunSpec 类型: " + type);
        };
    }

    private static long u32(IntFunction<Integer> word, int offset) {
        return ((long) (word.apply(offset) & 0xFFFF) << 16) | (word.apply(offset + 1) & 0xFFFF);
    }

    @Override
    public byte[] encode(CommandFrame cmd) {
        // SunSpec 可写寄存器（立即控制等）语义与量纲需逐型号确认，
        // 静默编码会把未知语义的写帧发到物理 DER——显式拒绝。
        throw new BusinessException(400, "SunSpec 暂不支持下行编码: " + cmd.functionCode());
    }

    private static int crc16(byte[] data, int len) {
        int crc = 0xFFFF;
        for (int i = 0; i < len; i++) {
            crc ^= data[i] & 0xFF;
            for (int b = 0; b < 8; b++) {
                crc = (crc & 1) != 0 ? (crc >> 1) ^ 0xA001 : crc >> 1;
            }
        }
        return crc & 0xFFFF;
    }
}
