package com.energy.iot.protocol;

import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;
import com.energy.device.thingmodel.RegisterMapCache;
import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link ModbusRtuCodec} 单元测试。上行解码：无映射回落占位表（无符号 16 位）、
 * int16 补码、int32/uint32 双寄存器、float32。下行编码：仅支持 scale=0 且
 * uint16/holding 的单寄存器写（独立黄金帧+CRC），无映射/缺参/缩放/多寄存器等一律 400 拒绝。
 */
@ExtendWith(MockitoExtension.class)
class ModbusRtuCodecTest {

    @Mock
    private RegisterMapCache registerMapCache;

    @InjectMocks
    private ModbusRtuCodec codec;

    /** 追加 Modbus CRC-16（低字节在前） */
    private byte[] withCrc(byte[] data) {
        int crc = 0xFFFF;
        for (byte b : data) {
            crc ^= b & 0xFF;
            for (int i = 0; i < 8; i++) {
                crc = (crc & 1) != 0 ? (crc >> 1) ^ 0xA001 : crc >> 1;
            }
        }
        byte[] frame = new byte[data.length + 2];
        System.arraycopy(data, 0, frame, 0, data.length);
        frame[data.length] = (byte) (crc & 0xFF);
        frame[data.length + 1] = (byte) (crc >> 8);
        return frame;
    }

    /** 功能码 03 响应帧：地址 1 + 字节数 + 寄存器数据（大端 2B/寄存器） */
    private byte[] frame(int... words) {
        byte[] body = new byte[3 + words.length * 2];
        body[0] = 0x01;
        body[1] = 0x03;
        body[2] = (byte) (words.length * 2);
        for (int i = 0; i < words.length; i++) {
            body[3 + i * 2] = (byte) (words[i] >> 8);
            body[4 + i * 2] = (byte) words[i];
        }
        return withCrc(body);
    }

    private static RegisterMapCache.RegisterDef def(String metric, int addr, int scale, String type) {
        return new RegisterMapCache.RegisterDef(metric, addr, scale, type);
    }

    @Test
    @DisplayName("无映射占位表：每字一指标（无符号 16 位），与既有语义兼容")
    void should_decodePlaceholderUnsignedPerWord_when_noMapping() {
        when(registerMapCache.byProduct(any())).thenReturn(List.of());
        List<TelemetryFrame> frames = codec.decode(
                frame(0x0064, 0x0BB8), DeviceContext.of("SN-1", "modbus"));
        assertEquals(2, frames.size());
        assertEquals("activePower", frames.get(0).metric());
        assertEquals(0, new BigDecimal("1.00").compareTo(frames.get(0).value()));
        assertEquals("soc", frames.get(1).metric());
        assertEquals(0, new BigDecimal("30.00").compareTo(frames.get(1).value()));
    }

    @Test
    @DisplayName("int16 按补码解码：0xFF9C ×10^-1 = -10.0（非 6542.8）")
    void should_decodeInt16Signed() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("temperature", 40101, 1, "int16")));
        List<TelemetryFrame> frames = codec.decode(
                frame(0xFF9C), DeviceContext.of("SN-1", "modbus", null, null, 9L));
        assertEquals(1, frames.size());
        assertEquals(0, new BigDecimal("-10.0").compareTo(frames.get(0).value()));
    }

    @Test
    @DisplayName("int32 读 2 寄存器（大端高字在前）：0x00010000 = 65536")
    void should_decodeInt32TwoRegisters() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("importKwh", 40101, 0, "int32")));
        List<TelemetryFrame> frames = codec.decode(
                frame(0x0001, 0x0000), DeviceContext.of("SN-1", "modbus", null, null, 9L));
        assertEquals(1, frames.size());
        assertEquals(0, new BigDecimal("65536").compareTo(frames.get(0).value()));
    }

    @Test
    @DisplayName("uint32 读 2 寄存器：0xFFFFFFFF = 4294967295（不转负数）")
    void should_decodeUint32Unsigned() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("importKwh", 40101, 0, "uint32")));
        List<TelemetryFrame> frames = codec.decode(
                frame(0xFFFF, 0xFFFF), DeviceContext.of("SN-1", "modbus", null, null, 9L));
        assertEquals(1, frames.size());
        assertEquals(0, new BigDecimal("4294967295").compareTo(frames.get(0).value()));
    }

    @Test
    @DisplayName("float32 读 2 寄存器（IEEE754 位型）")
    void should_decodeFloat32TwoRegisters() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("voltage", 40101, 0, "float32")));
        int bits = Float.floatToIntBits(230.5f);
        List<TelemetryFrame> frames = codec.decode(
                frame(bits >>> 16 & 0xFFFF, bits & 0xFFFF),
                DeviceContext.of("SN-1", "modbus", null, null, 9L));
        assertEquals(1, frames.size());
        assertEquals(0, BigDecimal.valueOf(230.5).compareTo(frames.get(0).value()));
    }

    @Test
    @DisplayName("32 位指标声明在帧尾但剩余字数不足：整指标丢弃，不错位错读")
    void should_skipIncompleteTailWord() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("importKwh", 40101, 0, "int32")));
        List<TelemetryFrame> frames = codec.decode(
                frame(0x0001), DeviceContext.of("SN-1", "modbus", null, null, 9L));
        assertTrue(frames.isEmpty(), "1 个字凑不齐 int32，不应产出错位帧");
    }

    @Test
    @DisplayName("混合布局：32 位指标消费 2 字后，后续 16 位指标紧跟其后（紧凑排列，无填充字）")
    void should_decodeMixed16And32BitLayout() {
        when(registerMapCache.byProduct(any())).thenReturn(List.of(
                def("importKwh", 40101, 0, "int32"),
                def("temperature", 40103, 1, "int16")));
        // 帧 3 个字：int32 占字 0-1（0x00010000=65536），int16 紧跟字 2（0xFF9C=-100）
        List<TelemetryFrame> frames = codec.decode(
                frame(0x0001, 0x0000, 0xFF9C),
                DeviceContext.of("SN-1", "modbus", null, null, 9L));
        assertEquals(2, frames.size());
        assertEquals("importKwh", frames.get(0).metric());
        assertEquals(0, new BigDecimal("65536").compareTo(frames.get(0).value()));
        assertEquals("temperature", frames.get(1).metric());
        assertEquals(0, new BigDecimal("-10.0").compareTo(frames.get(1).value()));
    }

    @Test
    @DisplayName("legacy holding/input 类型按无符号 16 位（既有映射行零影响）")
    void should_decodeLegacyHoldingAsUnsigned() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("activePower", 40101, 1, "holding")));
        List<TelemetryFrame> frames = codec.decode(
                frame(0x0FA0), DeviceContext.of("SN-1", "modbus", null, null, 9L));
        assertEquals(1, frames.size());
        assertEquals(0, new BigDecimal("400.0").compareTo(frames.get(0).value()));
    }

    // ---------- 下行 encode：仅支持 scale=0 uint16/holding 单寄存器，其余显式拒绝 ----------

    /** 独立黄金帧（CRC 由外部脚本按 CRC-16/MODBUS 预计算，不用 codec 自身 validate 自证） */
    private static final byte[] GOLDEN_40003_V100 = {
            0x01, 0x06, 0x00, 0x02, 0x00, 0x64, 0x29, (byte) 0xE1};

    private static final byte[] GOLDEN_ADDR10_V0 = {
            0x01, 0x06, 0x00, 0x0A, 0x00, 0x00, (byte) 0xA9, (byte) 0xC8};

    private static final byte[] GOLDEN_40011_V65535 = {
            0x01, 0x06, 0x00, 0x0A, (byte) 0xFF, (byte) 0xFF, (byte) 0xA8, 0x78};

    @Test
    @DisplayName("下行 0x06：scale0 holding 合法映射 → 黄金帧（40003→PDU 0x0002，值 100）")
    void should_encodeGoldenFrame_when_scale0HoldingMapping() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("setChargePower", 40003, 0, "holding")));
        assertArrayEquals(GOLDEN_40003_V100, codec.encode(new CommandFrame("SN-1",
                "setChargePower", java.util.Map.of("value", 100), null, 9L)));
    }

    @Test
    @DisplayName("下行 0x06：scale0 uint16 映射同样合法（40011→PDU 0x000A，值 65535 边界）")
    void should_encodeGoldenFrame_when_uint16Mapping() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("activePower", 40011, 0, "uint16")));
        assertArrayEquals(GOLDEN_40011_V65535, codec.encode(new CommandFrame("SN-1",
                "activePower", java.util.Map.of("value", 65535), null, 9L)));
    }

    @Test
    @DisplayName("下行 0x06：显式 0 是合法写值（0 基址映射地址原样使用）")
    void should_encodeExplicitZeroValue() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("setChargePower", 10, 0, "holding")));
        assertArrayEquals(GOLDEN_ADDR10_V0, codec.encode(new CommandFrame("SN-1",
                "setChargePower", java.util.Map.of("value", 0), null, 9L)));
    }

    @Test
    @DisplayName("下行 0x06：power 兼容别名仍可用；与 value 同时给出且一致时合法")
    void should_acceptPowerAliasAndConsistentPair() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("setChargePower", 40003, 0, "holding")));
        assertArrayEquals(GOLDEN_40003_V100, codec.encode(new CommandFrame("SN-1",
                "setChargePower", java.util.Map.of("power", 100), null, 9L)));
        assertArrayEquals(GOLDEN_40003_V100, codec.encode(new CommandFrame("SN-1",
                "setChargePower", java.util.Map.of("value", 100, "power", "100"), null, 9L)));
    }

    @Test
    @DisplayName("下行 0x06：无功能映射显式 400 拒绝，不再回落占位寄存器写值")
    void should_rejectUnmappedFunction() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> codec.encode(new CommandFrame("SN-1", "restart", java.util.Map.of(), null, 9L)));
        assertEquals(400, e.getCode());
        verify(registerMapCache).byProduct(9L);
    }

    @Test
    @DisplayName("审计样例 restart+{}：有其他映射但 restart 无映射、无参数，必须 400 拒绝")
    void should_rejectRestartWithEmptyParams_when_otherMappingsExist() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("setChargePower", 40003, 0, "holding")));
        BusinessException e = assertThrows(BusinessException.class,
                () -> codec.encode(new CommandFrame("SN-1", "restart", java.util.Map.of(), null, 9L)));
        assertEquals(400, e.getCode());
    }

    @Test
    @DisplayName("下行 0x06：缺参/scale/多寄存器类型/input/未知类型/矛盾/非法值一律 400")
    void should_rejectUnsupportedOrMalformedWrites() {
        // 合法映射但缺 value/power（漏参曾默认补 0 直写设备）
        reject(List.of(def("setChargePower", 40003, 0, "holding")),
                "setChargePower", java.util.Map.of());
        // 非零 scale（审计样例：scale2 写 10 曾被错误放行为原值写入）
        reject(List.of(def("activePower", 40011, 2, "int32")),
                "activePower", java.util.Map.of("value", 10));
        // 多寄存器 32 位类型与有符号 16 位不支持下行
        reject(List.of(def("activePower", 40011, 0, "int32")),
                "activePower", java.util.Map.of("value", 10));
        reject(List.of(def("soc", 40011, 0, "uint32")), "soc", java.util.Map.of("value", 1));
        reject(List.of(def("voltage", 40011, 0, "float32")), "voltage", java.util.Map.of("value", 1));
        reject(List.of(def("temperature", 40011, 1, "int16")),
                "temperature", java.util.Map.of("value", 1));
        // input 为只读区，不能作写目的；未知类型拒绝
        reject(List.of(def("activePower", 30011, 0, "input")),
                "activePower", java.util.Map.of("value", 10));
        reject(List.of(def("switchOn", 10, 0, "coil")), "switchOn", java.util.Map.of("value", 1));
        // value/power 同时给出且矛盾
        reject(List.of(def("setChargePower", 40003, 0, "holding")),
                "setChargePower", java.util.Map.of("value", 100, "power", 200));
        // 非整数（小数/文本）
        reject(List.of(def("setChargePower", 40003, 0, "holding")),
                "setChargePower", java.util.Map.of("value", 10.5));
        reject(List.of(def("setChargePower", 40003, 0, "holding")),
                "setChargePower", java.util.Map.of("value", "abc"));
        // 负数 / 超 16 位
        reject(List.of(def("setChargePower", 40003, 0, "holding")),
                "setChargePower", java.util.Map.of("value", -1));
        reject(List.of(def("setChargePower", 40003, 0, "holding")),
                "setChargePower", java.util.Map.of("value", 70000));
        // 同功能映射多义
        reject(List.of(def("setChargePower", 40003, 0, "holding"),
                        def("setChargePower", 40005, 0, "uint16")),
                "setChargePower", java.util.Map.of("value", 1));
    }

    @Test
    @DisplayName("下行 0x06：映射地址越界拒绝编码，不静默写错寄存器")
    void should_rejectOutOfRangeAddress() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("setChargePower", 70000, 0, "holding")));
        assertThrows(BusinessException.class,
                () -> codec.encode(new CommandFrame("SN-1", "setChargePower",
                        java.util.Map.of("value", 1), null, 9L)));
    }

    /** 断言给定映射+参数下 encode 抛 code=400 的 BusinessException */
    private void reject(List<RegisterMapCache.RegisterDef> defs, String function,
                        java.util.Map<String, Object> params) {
        when(registerMapCache.byProduct(any())).thenReturn(defs);
        BusinessException e = assertThrows(BusinessException.class,
                () -> codec.encode(new CommandFrame("SN-1", function, params, null, 9L)));
        assertEquals(400, e.getCode());
    }
}
