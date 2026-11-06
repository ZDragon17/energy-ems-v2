package com.energy.iot.protocol;

import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Iec104Codec} 最小适配器单元测试：
 * APDU 帧头校验、M_ME_NC 短浮点遥测解码（IOA 映射 + float 大端）、
 * C_SC_NA 遥控编码、模拟器帧语义回环。
 */
class Iec104CodecTest {

    private final Iec104Codec codec = new Iec104Codec();

    /** 构造 M_ME_NC APDU：0x68 + len + I 帧控制域 + ASDU（类型标识以参数为准） */
    private byte[] apdu(int type, byte[] asdu) {
        asdu[0] = (byte) type;
        byte[] apdu = new byte[6 + asdu.length];
        apdu[0] = 0x68;
        apdu[1] = (byte) (4 + asdu.length);
        apdu[2] = 0x04; apdu[3] = 0x00; apdu[4] = 0x00; apdu[5] = 0x00;
        System.arraycopy(asdu, 0, apdu, 6, asdu.length);
        return apdu;
    }

    /** 单信息对象：IOA 3B LSB + float 4B 大端 + CP56Time2a 7B */
    private byte[] object(int ioa, float v) {
        int bits = Float.floatToIntBits(v);
        return new byte[]{
                (byte) ioa, (byte) (ioa >> 8), (byte) (ioa >> 16),
                (byte) (bits >> 24), (byte) (bits >> 16), (byte) (bits >> 8), (byte) bits,
                0, 0, 0, 0, 0, 0, 0
        };
    }

    private byte[] telemetryAsdu(int count, byte[]... objects) {
        byte[] asdu = new byte[6 + objects.length * 14];
        asdu[0] = 13;                       // M_ME_NC
        asdu[1] = (byte) count;             // VSQ
        asdu[2] = 0x06; asdu[3] = 0x00;    // COT 周期
        asdu[4] = 0x01; asdu[5] = 0x00;    // 公共地址
        int off = 6;
        for (byte[] o : objects) {
            System.arraycopy(o, 0, asdu, off, 14);
            off += 14;
        }
        return asdu;
    }

    @Test
    @DisplayName("帧头校验：0x68 + 长度自洽合法，错位长度/短帧拒绝")
    void should_validateApduLength() {
        byte[] good = apdu(13, telemetryAsdu(1, object(1, 88.5f)));
        assertTrue(codec.validate(good));
        byte[] badLen = good.clone();
        badLen[1] = (byte) (badLen[1] + 1); // 长度与总长不符
        assertFalse(codec.validate(badLen));
        assertFalse(codec.validate(new byte[]{0x68, 0x05})); // 短帧
        assertFalse(codec.validate(new byte[]{0x69, 0x0A, 0, 0, 0, 0, 0, 0, 0, 0})); // 非 0x68 起始
    }

    @Test
    @DisplayName("M_ME_NC 双对象解码：IOA 1→pvPower、2→temperature，float 大端还原")
    void should_decodeTwoFloatObjects() {
        byte[] payload = apdu(13, telemetryAsdu(2, object(1, 88.5f), object(2, 31.25f)));
        List<TelemetryFrame> frames = codec.decode(payload, DeviceContext.of("DEMO-INV-101", "iec104"));
        assertEquals(2, frames.size());
        assertEquals("pvPower", frames.get(0).metric());
        assertEquals(0, BigDecimal.valueOf(88.5).compareTo(frames.get(0).value()));
        assertEquals("DEMO-INV-101", frames.get(0).sn());
        assertEquals("temperature", frames.get(1).metric());
        assertEquals(0, BigDecimal.valueOf(31.25).compareTo(frames.get(1).value()));
    }

    @Test
    @DisplayName("SQ=1 连续寻址：最小子集不支持，整帧忽略")
    void should_ignoreSqConsecutiveAddressing() {
        byte[] asdu = telemetryAsdu(2, object(1, 10.0f), object(2, 20.0f));
        asdu[1] = (byte) (0x80 | 2); // VSQ 高位置 SQ=1
        List<TelemetryFrame> frames = codec.decode(apdu(13, asdu), DeviceContext.of("SN-1", "iec104"));
        assertTrue(frames.isEmpty(), "SQ=1 超出最小子集，应整帧忽略");
    }

    @Test
    @DisplayName("非遥测类型（如遥控确认）与未知 IOA：最小子集忽略，不产出脏帧")
    void should_ignoreUnsupportedTypesAndIoa() {
        // 类型 46 (C_SE_NC 设值) 非最小子集 → 忽略
        byte[] other = apdu(46, telemetryAsdu(1, object(1, 1.0f)));
        assertTrue(codec.decode(other, DeviceContext.of("SN-1", "iec104")).isEmpty());
        // 未知 IOA 9 → 跳过
        List<TelemetryFrame> frames = codec.decode(
                apdu(13, telemetryAsdu(1, object(9, 1.0f))), DeviceContext.of("SN-1", "iec104"));
        assertTrue(frames.isEmpty());
    }

    @Test
    @DisplayName("模拟器帧语义回环：publishIec104 编码的帧可被 codec 原样解码")
    void should_roundtripSimulatorFrame() {
        // 与 TelemetrySimulator.publishIec104 相同的布局：2 对象（pvPower/temperature）
        byte[] asdu = telemetryAsdu(2, object(1, 45.6f), object(2, 28.9f));
        byte[] payload = apdu(13, asdu);
        List<TelemetryFrame> frames = codec.decode(payload, DeviceContext.of("DEMO-INV-201", "iec104"));
        assertEquals(2, frames.size());
        assertEquals("pvPower", frames.get(0).metric());
        // float 语义：值从 IEEE754 单精度还原，与 Float.floatToIntBits 源一致
        assertEquals(0, BigDecimal.valueOf(45.6f).compareTo(frames.get(0).value()));
        assertEquals("temperature", frames.get(1).metric());
        assertEquals(0, BigDecimal.valueOf(28.9f).compareTo(frames.get(1).value()));
    }

    @Test
    @DisplayName("C_SC_NA 遥控编码：IOA=1 单点 ON/OFF 命令帧可校验通过")
    void should_encodeRemoteCommand() {
        byte[] on = codec.encode(new CommandFrame("DEMO-INV-101", "setOn",
                java.util.Map.of("on", true), "req-1", 2L));
        assertTrue(codec.validate(on));
        assertEquals(45, on[6] & 0xFF);      // C_SC_NA（ASDU 类型标识）
        // SCO 在 asdu[9] = apdu[6+9]=apdu[15]
        assertEquals(0x01, on[15] & 0xFF);  // ON
        byte[] off = codec.encode(new CommandFrame("DEMO-INV-101", "setOn",
                java.util.Map.of("on", false), "req-2", 2L));
        assertEquals(0x00, off[15] & 0xFF); // OFF
    }
}
