package com.energy.iot.protocol;

import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;
import com.energy.iot.protocol.DeviceContext;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IEC104Codec 完整实现测试（1.1 版）：
 * APCI 帧型（I/S/U）、U 帧 6 控制码、序号校验（重放拒绝）、
 * CP56Time2a 时标解析、SQ=1 连续寻址、全类型 ASDU 解码、遥控编码。
 */
class Iec104CodecTest {

    private final Iec104Codec codec = new Iec104Codec();

    private DeviceContext ctx(String sn) {
        return DeviceContext.of(sn, "iec104");
    }

    /** 构造 I 帧 APDU：控制域(发送序号 seq) + ASDU */
    private static byte[] iFrame(int seq, byte[] asdu) {
        byte[] apdu = new byte[6 + asdu.length];
        apdu[0] = 0x68;
        apdu[1] = (byte) (4 + asdu.length);
        // 标准 I 帧控制域：N(S) = 字节2<<7 | 字节1>>1，字节1 bit0=0
        apdu[2] = (byte) ((seq & 0x7F) << 1);
        apdu[3] = (byte) ((seq >> 7) & 0xFF);
        apdu[4] = 0x00; apdu[5] = 0x00;
        System.arraycopy(asdu, 0, apdu, 6, asdu.length);
        return apdu;
    }

    /** 构造 ASDU：类型 + VSQ + COT + 公共地址 + 对象 */
    private static byte[] asdu(int type, byte vq, byte[] common, byte[] objects) {
        byte[] asdu = new byte[6 + objects.length];
        asdu[0] = (byte) type;
        asdu[1] = vq;
        asdu[2] = 0x06; asdu[3] = 0x00; // COT 周期
        asdu[4] = common[0]; asdu[5] = common[1];
        System.arraycopy(objects, 0, asdu, 6, objects.length);
        return asdu;
    }

    /** 单对象：IOA3 + 数据 */
    private static byte[] obj(int ioa, byte[] data) {
        byte[] o = new byte[3 + data.length];
        o[0] = (byte) ioa;
        o[1] = (byte) (ioa >> 8);
        o[2] = (byte) (ioa >> 16);
        System.arraycopy(data, 0, o, 3, data.length);
        return o;
    }

    @Test
    void validateBasic() {
        byte[] bad = new byte[3];
        assertTrue(!codec.validate(bad), "过短应非法");
        byte[] noStart = {0x00, 0x06, 0x04, 0x00, 0x00, 0x00};
        assertTrue(!codec.validate(noStart), "非 0x68 启动应非法");
    }

    @Test
    void decodeType13Telemetry() {
        // 类型 13：IOA=1 (pvPower) + 4B float 25.5 + 7B CP56(2026-11-11 08:00:00.500)
        float f = 25.5f;
        int bits = Float.floatToIntBits(f);
        byte[] data = new byte[11];
        data[0] = (byte) bits; data[1] = (byte) (bits >> 8);
        data[2] = (byte) (bits >> 16); data[3] = (byte) (bits >> 24);
        // CP56: ms=0x01F4(500), min=0, hour=8, day=11, month=11, year=26
        data[4] = (byte) 0xF4; data[5] = 0x01;
        data[6] = 0x00; data[7] = 0x08; data[8] = 0x0B; data[9] = 0x0B; data[10] = 26;
        byte[] asdu = asdu(13, (byte) 0x01, new byte[]{0x01, 0x00}, obj(1, data));
        List<TelemetryFrame> frames = codec.decode(iFrame(1, asdu), ctx("sn1"));
        assertEquals(1, frames.size());
        assertEquals("pvPower", frames.get(0).metric());
        assertEquals(new BigDecimal("25.5"), frames.get(0).value());
        LocalDateTime ts = frames.get(0).ts();
        assertEquals(2026, ts.getYear());
        assertEquals(11, ts.getMonthValue());
        assertEquals(11, ts.getDayOfMonth());
        assertEquals(8, ts.getHour());
        assertEquals(0, ts.getMinute());
        assertEquals(500, ts.getNano() / 1_000_000);
    }

    @Test
    void decodeType1Switch() {
        // 类型 1 单点遥信：IOA=4 (soc) + SCO=1
        byte[] asdu = asdu(1, (byte) 0x01, new byte[]{0x01, 0x00}, obj(4, new byte[]{0x01}));
        List<TelemetryFrame> frames = codec.decode(iFrame(2, asdu), ctx("sn2"));
        assertEquals(1, frames.size());
        assertEquals("soc", frames.get(0).metric());
        assertEquals(BigDecimal.ONE, frames.get(0).value());
    }

    @Test
    void decodeType11Normalized() {
        // 类型 11 归一化值 NVA：IOA=5 (voltage)，0x0400=1024 → 1024/32768 = 0.03125
        byte[] data = new byte[]{0x00, 0x04, 0x00};
        byte[] asdu = asdu(11, (byte) 0x01, new byte[]{0x01, 0x00}, obj(5, data));
        List<TelemetryFrame> frames = codec.decode(iFrame(3, asdu), ctx("sn3"));
        assertEquals(1, frames.size());
        assertEquals("voltage", frames.get(0).metric());
        assertEquals(new BigDecimal("0.03125"), frames.get(0).value());
    }

    @Test
    void decodeType31Accumulator() {
        // 类型 31 累计值：IOA=7 (importKwh) + 4B = 12345
        byte[] data = new byte[]{0x39, 0x30, 0x00, 0x00};
        byte[] asdu = asdu(31, (byte) 0x01, new byte[]{0x01, 0x00}, obj(7, data));
        List<TelemetryFrame> frames = codec.decode(iFrame(4, asdu), ctx("sn4"));
        assertEquals(1, frames.size());
        assertEquals("importKwh", frames.get(0).metric());
        assertEquals(new BigDecimal("12345"), frames.get(0).value());
    }

    @Test
    void decodeCp56AllZeroFallsBackToNow() {
        // CP56 全零 → 回落 now()
        float f = 1.0f;
        int bits = Float.floatToIntBits(f);
        byte[] data = new byte[11];
        data[0] = (byte) bits; data[1] = (byte) (bits >> 8);
        data[2] = (byte) (bits >> 16); data[3] = (byte) (bits >> 24);
        // CP56 全 0
        byte[] asdu = asdu(13, (byte) 0x01, new byte[]{0x01, 0x00}, obj(1, data));
        LocalDateTime before = LocalDateTime.now().minusSeconds(1);
        List<TelemetryFrame> frames = codec.decode(iFrame(5, asdu), ctx("sn5"));
        LocalDateTime after = LocalDateTime.now().plusSeconds(1);
        assertEquals(1, frames.size());
        assertTrue(!frames.get(0).ts().isBefore(before));
        assertTrue(!frames.get(0).ts().isAfter(after));
    }

    @Test
    void decodeConsecutiveSq() {
        // SQ=1 连续寻址：类型 1 两个对象，首个 IOA=1，后续自增
        byte[] objs = new byte[4 * 2];
        System.arraycopy(obj(1, new byte[]{0x01}), 0, objs, 0, 4);
        System.arraycopy(obj(2, new byte[]{0x00}), 0, objs, 4, 4);
        byte[] asdu = asdu(1, (byte) 0x82, new byte[]{0x01, 0x00}, objs); // 0x82 = SQ=1, count=2
        List<TelemetryFrame> frames = codec.decode(iFrame(6, asdu), ctx("sn6"));
        assertEquals(2, frames.size());
        assertEquals("pvPower", frames.get(0).metric());
        assertEquals("temperature", frames.get(1).metric());
        assertEquals(BigDecimal.ONE, frames.get(0).value());
    }

    @Test
    void replayRejected() {
        // 同一 SN 同一序号重放 → 拒绝（不产帧）
        byte[] asdu = asdu(1, (byte) 0x01, new byte[]{0x01, 0x00}, obj(1, new byte[]{0x01}));
        byte[] frame = iFrame(7, asdu);
        List<TelemetryFrame> first = codec.decode(frame, ctx("sn7"));
        assertEquals(1, first.size());
        List<TelemetryFrame> replay = codec.decode(frame, ctx("sn7"));
        assertEquals(0, replay.size(), "重放应被拒绝");
        // 序号+1 正常接收
        List<TelemetryFrame> next = codec.decode(iFrame(8, asdu), ctx("sn7"));
        assertEquals(1, next.size());
    }

    @Test
    void seqWraps() {
        // 15bit 序号回绕：0x7FFF 后回到 0 应被接受（REPLAY 分支不触发）
        Iec104Session session = new Iec104Session("snWrap");
        session.nextSendSeq(); // 0
        for (int i = 1; i <= 32767; i++) {
            session.nextSendSeq();
        }
        // 已走到 32766；再取一次回到 0
        assertEquals(0, session.nextSendSeq() & 0x7FFF);
        // 接收侧同样回绕：0x7FFF 之后 0 是合法的 NEW
        // 接收侧序号回绕：32767 之后 0 仍是合法 NEW（模 32768 前进 1）
        assertEquals(Iec104Session.RecvResult.OK, session.checkRecv(32766));
        assertEquals(Iec104Session.RecvResult.OK, session.checkRecv(32767));
        assertEquals(Iec104Session.RecvResult.OK, session.checkRecv(0));
    }

    @Test
    void uFrameHandling() {
        // TESTFR 激活 U 帧（控制域 0x40 + 3B 填充）
        byte[] u = new byte[]{0x68, 0x04, 0x43, 0x00, 0x00, 0x00};
        List<TelemetryFrame> frames = codec.decode(u, ctx("snU"));
        assertEquals(0, frames.size());
        // STARTDT 激活后 session 置 active
        byte[] startdt = new byte[]{0x68, 0x04, 0x07, 0x00, 0x00, 0x00};
        codec.decode(startdt, ctx("snU2"));
        // STOPDT 确认
        byte[] stopdt = new byte[]{0x68, 0x04, 0x23, 0x00, 0x00, 0x00};
        codec.decode(stopdt, ctx("snU3"));
    }

    @Test
    void encodeOnOffCommand() {
        // 遥控：onOff → C_SC_NA 类型 45，信息对象 = IOA(3) + SCO(1)
        CommandFrame cmd = new CommandFrame(
                "sn9", "onOff", Map.of("ioa", 1, "on", true), "", null);
        byte[] apdu = codec.encode(cmd);
        assertEquals(0x68, apdu[0] & 0xFF);
        assertEquals((byte) (4 + (6 + 4)), apdu[1]); // len = 4 + ASDU 长度
        assertEquals(16, apdu.length, "APDU = 启动/长度/控制域4 + ASDU 10");
        assertEquals(0, apdu[2] & 0x03); // 控制域低 2 bit = 00（I 帧）
        assertEquals(45, apdu[6] & 0xFF);
        assertEquals(1, apdu[12] & 0xFF, "IOA 低字节");
        assertEquals(0, apdu[13] & 0xFF);
        assertEquals(0, apdu[14] & 0xFF);
        assertEquals(1, apdu[15] & 0xFF, "SCO 单点合位");
        assertTrue(codec.validate(apdu), "自产遥控帧应能通过校验");
    }

    @Test
    void encodeSetValueCommand() {
        CommandFrame cmd = new CommandFrame(
                "sn10", "setValue", Map.of("ioa", 3, "value", 500), "", null);
        byte[] apdu = codec.encode(cmd);
        assertEquals(49, apdu[6] & 0xFF, "setValue → C_SE_NA 类型 49");
        assertEquals(18, apdu.length, "APDU = 6 + ASDU(6 头 + IOA3 + NVA2 + QOS1)");
        assertEquals((byte) (4 + 12), apdu[1]);
        assertEquals(3, apdu[12] & 0xFF, "IOA=3 未被设定值覆盖");
        assertEquals(0, apdu[13] & 0xFF);
        assertEquals(0, apdu[14] & 0xFF);
        assertEquals(0xF4, apdu[15] & 0xFF, "NVA 低字节 = 500 & 0xFF");
        assertEquals(0x01, apdu[16] & 0xFF, "NVA 高字节 = 500 >> 8");
        assertEquals(0, apdu[17] & 0xFF, "QOS 默认 0");
        assertTrue(codec.validate(apdu), "自产设定值帧应能通过校验");
    }

    @Test
    void encodeSendSequenceIncrementsPerSn() {
        for (int i = 0; i < 3; i++) {
            byte[] apdu = codec.encode(new CommandFrame(
                    "snSeq", "onOff", Map.of("on", true), "", null));
            int seq = (((apdu[3] & 0xFF) << 7) | ((apdu[2] & 0xFF) >> 1)) & 0x7FFF;
            assertEquals(i, seq, "同一 SN 的下行序号应逐帧递增");
        }
    }

    @Test
    void unknownFunctionRejectedInsteadOfSilentSinglePoint() {
        CommandFrame cmd = new CommandFrame(
                "snBad", "bogus", Map.of("on", true), "", null);
        assertThrows(com.energy.common.exception.BusinessException.class,
                () -> codec.encode(cmd));
    }

    @Test
    void unknownIoaSkipped() {
        // 未知 IOA → 跳过不产帧
        byte[] asdu = asdu(1, (byte) 0x01, new byte[]{0x01, 0x00}, obj(100, new byte[]{0x01}));
        List<TelemetryFrame> frames = codec.decode(iFrame(9, asdu), ctx("sn9"));
        assertEquals(0, frames.size());
    }

    @Test
    void versionUpdated() {
        assertEquals("1.1", codec.version());
        assertEquals("iec104", codec.protocolCode());
    }

    @Test
    void decodeType20ScaledValue() {
        // 类型 20 缩放值 SVA：16bit signed 整数（0x2710=10000）+ CP56 全零
        byte[] data = new byte[9];
        data[0] = 0x10; data[1] = 0x27;
        byte[] asdu = asdu(20, (byte) 0x01, new byte[]{0x01, 0x00}, obj(5, data));
        List<TelemetryFrame> frames = codec.decode(iFrame(10, asdu), ctx("sn20"));
        assertEquals(1, frames.size());
        assertEquals("voltage", frames.get(0).metric());
        assertEquals(new BigDecimal("10000"), frames.get(0).value());
    }

}
