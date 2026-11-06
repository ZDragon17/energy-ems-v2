package com.energy.iot.protocol;

import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;
import com.energy.device.thingmodel.RegisterMapCache;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link ModbusRtuCodec} 寄存器类型解码单元测试：
 * 无映射回落占位表（无符号 16 位）、int16 补码、int32/uint32 双寄存器、float32。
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

    @Test
    @DisplayName("下行 0x06：4xxxx 编号换算为 PDU 0 基址（40001 → 0x0000）")
    void should_encodeHoldingAddressAsZeroBase() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("setChargePower", 40003, 2, "holding")));
        byte[] out = codec.encode(new CommandFrame("SN-1", "setChargePower",
                java.util.Map.of("value", 100), null, 9L));
        assertEquals(0x06, out[1] & 0xFF);
        assertEquals(0x00, out[2] & 0xFF);
        assertEquals(0x02, out[3] & 0xFF);
        assertEquals(0x00, out[4] & 0xFF);
        assertEquals(0x64, out[5] & 0xFF);
        assertEquals(0, java.util.Arrays.compare(out, withCrc(java.util.Arrays.copyOf(out, 6))));
    }

    @Test
    @DisplayName("下行 0x06：无映射回落 40001，线上地址为 0x0000")
    void should_encodePlaceholderAddressAsZeroBase() {
        when(registerMapCache.byProduct(any())).thenReturn(List.of());
        byte[] out = codec.encode(new CommandFrame("SN-1", "setChargePower",
                java.util.Map.of("value", 1), null, 9L));
        assertEquals(0x00, out[2] & 0xFF);
        assertEquals(0x00, out[3] & 0xFF);
    }

    @Test
    @DisplayName("下行 0x06：映射表已是 0 基址（不在 4xxxx 段）时原样写入")
    void should_encodeZeroBasedAddressUnchanged() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("setChargePower", 10, 0, "holding")));
        byte[] out = codec.encode(new CommandFrame("SN-1", "setChargePower",
                java.util.Map.of("value", 0), null, 9L));
        assertEquals(0x00, out[2] & 0xFF);
        assertEquals(0x0A, out[3] & 0xFF);
    }

    @Test
    @DisplayName("下行 0x06：地址越界拒绝编码，不静默写错寄存器")
    void should_rejectOutOfRangeAddress() {
        when(registerMapCache.byProduct(any()))
                .thenReturn(List.of(def("setChargePower", 70000, 0, "holding")));
        assertThrows(com.energy.common.exception.BusinessException.class,
                () -> codec.encode(new CommandFrame("SN-1", "setChargePower",
                        java.util.Map.of("value", 1), null, 9L)));
    }
}
