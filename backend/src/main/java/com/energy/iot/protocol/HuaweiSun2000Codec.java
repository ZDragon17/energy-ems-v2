package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;
import com.energy.device.thingmodel.RegisterMapCache;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 华为 SUN2000 协议解码器：按真实设备的稀疏绝对寄存器地址解析 Modbus RTU FC03 响应块。
 *
 * <p>与通用 {@link ModbusRtuCodec} 的区别（两者不可互相替代）：</p>
 * <ul>
 *   <li>通用 codec 假设帧内寄存器按「映射顺序紧凑排列，每指标占 2 寄存器」，
 *       适用于自有网关把指标打包上报的场景；</li>
 *   <li>华为设备返回的是<b>连续地址块</b>：地址就是厂商点位表里的绝对编号
 *       （32080 直接读 32080，不做 4xxxx 减 1），中间有空洞，16/32 位混排；
 *       一次 FC03 最多 32 个寄存器，网关按预定义块轮询。</li>
 * </ul>
 *
 * <p>RTU 响应帧本身不带起始地址，且仅凭帧长度推断存在歧义（2 寄存器块可同时
 * 匹配多个点位簇）。因此起始地址必须由传输层显式写入
 * {@link DeviceContext#frameStart()}（网关上报 topic：{@code energy/{sn}/telemetry/{start}}）。
 * <b>缺失即拒绝解码</b>（fail-closed），绝不猜测地址——猜错的代价是金额/告警
 * 基于错误遥测计算。</p>
 *
 * <p>上行点位与 gain 来自华为 Solar Inverter Modbus Interface Definitions；
 * 有产品物模型映射时以映射为准，无映射时回落内置点位表。下行为显式不支持
 * （未确认可写寄存器语义前拒绝编码，避免误写物理设备）。</p>
 */
@Component
@RequiredArgsConstructor
public class HuaweiSun2000Codec implements ProtocolCodec {

    public static final String PROTOCOL_CODE = "huawei-sun2000";

    /** 华为固件对单次 FC03 读取的寄存器数上限，超过返回异常 0x02 */
    private static final int MAX_BLOCK_REGISTERS = 32;

    /** 内置点位表：metric, 绝对地址, scale(10^-scale = gain 倒数), 类型 */
    private record BuiltinPoint(String metric, int addr, int scale, String type) {
        int words() {
            return switch (type) {
                case "int32", "uint32", "float32" -> 2;
                default -> 1;
            };
        }
    }

    private static final List<BuiltinPoint> BUILTIN = List.of(
            new BuiltinPoint("dcPower", 32064, 3, "int32"),
            new BuiltinPoint("activePower", 32080, 3, "int32"),
            new BuiltinPoint("reactivePower", 32082, 3, "int32"),
            new BuiltinPoint("powerFactor", 32084, 3, "int16"),
            new BuiltinPoint("gridFrequency", 32085, 2, "uint16"),
            new BuiltinPoint("efficiency", 32086, 2, "uint16"),
            new BuiltinPoint("innerTemp", 32087, 1, "int16"),
            new BuiltinPoint("deviceStatus", 32089, 0, "uint16"),
            new BuiltinPoint("faultCode", 32090, 0, "uint16"),
            new BuiltinPoint("totalYield", 32106, 2, "uint32"),
            new BuiltinPoint("dailyYield", 32114, 2, "uint32"),
            new BuiltinPoint("gridPower", 37113, 0, "int32"));

    private final RegisterMapCache registerMapCache;

    @Override
    public String protocolCode() {
        return PROTOCOL_CODE;
    }

    @Override
    public String version() {
        return "sun2000-modbus-v1";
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
        return crc16(payload, payload.length - 2) == ((payload[payload.length - 2] & 0xFF)
                | ((payload[payload.length - 1] & 0xFF) << 8));
    }

    @Override
    public List<TelemetryFrame> decode(byte[] payload, DeviceContext ctx) {
        if (!validate(payload)) {
            throw new BusinessException(500, "华为 SUN2000 帧校验失败（CRC/长度/功能码）");
        }
        int registerCount = (payload[2] & 0xFF) / 2;
        if (registerCount == 0 || registerCount > MAX_BLOCK_REGISTERS) {
            throw new BusinessException(500, "SUN2000 FC03 寄存器数超出 1.."
                    + MAX_BLOCK_REGISTERS + ": " + registerCount);
        }
        ByteBuffer buf = ByteBuffer.wrap(payload, 3, registerCount * 2).order(ByteOrder.BIG_ENDIAN);
        String sn = ctx.sn() != null && !ctx.sn().isEmpty() ? ctx.sn() : "sun2000-1";

        Integer start = ctx.frameStart();
        if (start == null || start < 0 || start + registerCount > 0xFFFF) {
            throw new BusinessException(500, "SUN2000 帧缺少合法起始寄存器地址"
                    + "（须由网关在 topic 第四段携带 start）——拒绝猜测地址");
        }
        List<PointView> points = pointsOf(ctx.productId());
        List<TelemetryFrame> frames = new ArrayList<>();
        for (PointView p : points) {
            int offset = p.addr() - start;
            if (offset < 0 || offset + p.words() > registerCount) {
                continue; // 该点位不在当前块内
            }
            // 双寄存器值高字在前。ByteBuffer.wrap(array,3,...) 只移动 position/limit，
            // 底层数组索引不变，线格式第 3 字节仍是 array[3]，故 position 须加回 3。
            buf.position(3 + offset * 2);
            String type = p.type();
            BigDecimal value = switch (type.toLowerCase()) {
                case "int32" -> BigDecimal.valueOf(buf.getInt()).movePointLeft(p.scale());
                case "uint32" -> BigDecimal.valueOf(buf.getInt() & 0xFFFFFFFFL).movePointLeft(p.scale());
                case "int16" -> BigDecimal.valueOf(buf.getShort()).movePointLeft(p.scale());
                default -> BigDecimal.valueOf(buf.getShort() & 0xFFFF).movePointLeft(p.scale());
            };
            frames.add(new TelemetryFrame(sn, p.metric(), value, LocalDateTime.now()));
        }
        return frames;
    }

    @Override
    public byte[] encode(CommandFrame cmd) {
        // 上行专用：厂商可写寄存器（功率限制等）的语义与工程值换算尚未与设备确认，
        // 静默编码会把未知语义的写帧发到物理逆变器——显式拒绝，等确认后再开。
        throw new BusinessException(400, "华为 SUN2000 暂不支持下行编码: " + cmd.functionCode());
    }

    private List<PointView> pointsOf(Long productId) {
        List<RegisterMapCache.RegisterDef> mapped = registerMapCache.byProduct(productId);
        if (mapped != null && !mapped.isEmpty()) {
            return mapped.stream()
                    .map(d -> new PointView(d.metric(), d.registerAddr(), d.scale(), d.registerType()))
                    .toList();
        }
        return BUILTIN.stream()
                .map(p -> new PointView(p.metric(), p.addr(), p.scale(), p.type()))
                .toList();
    }

    private record PointView(String metric, int addr, int scale, String type) {
        int words() {
            return switch (type == null ? "" : type.toLowerCase()) {
                case "int32", "uint32", "float32" -> 2;
                default -> 1;
            };
        }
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
