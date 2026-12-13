package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 设备端压缩上报：编码识别、解压、两级上限 fail-closed。 */
class PayloadCompressionUtilTest {

    private PayloadCompressionUtil util;

    @BeforeEach
    void setUp() {
        util = new PayloadCompressionUtil();
        ReflectionTestUtils.setField(util, "enabled", true);
        ReflectionTestUtils.setField(util, "maxPacketBytes", 65536);
        ReflectionTestUtils.setField(util, "maxDecompressedBytes", 262144);
    }

    @Test
    void should_decompressGzipByMagicOrHint() {
        byte[] raw = "[[\"P\",8560]]".getBytes(StandardCharsets.UTF_8);
        byte[] gz = gzip(raw);
        assertArrayEquals(raw, util.decompress(gz, null), "magic byte 应识别 gzip");
        assertArrayEquals(raw, util.decompress(gz, "gz"), "topic 标记应识别 gzip");
    }

    @Test
    void should_decompressZlibByMagicOrHint() {
        byte[] raw = "{\"metric\":\"activePower\",\"value\":8560}".getBytes(StandardCharsets.UTF_8);
        byte[] def = deflate(raw);
        assertArrayEquals(raw, util.decompress(def, null), "magic byte 应识别 zlib");
        assertArrayEquals(raw, util.decompress(def, "def"), "topic 标记应识别 deflate");
    }

    @Test
    void should_keepUncompressedPayloadUnchanged() {
        byte[] raw = "[{\"metric\":\"activePower\",\"value\":8560}]".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(raw, util.decompress(raw, null));
        assertEquals(PayloadCompressionUtil.Encoding.NONE, util.resolve(raw, null));
    }

    @Test
    void should_rejectOversizedCompressedPacket() {
        ReflectionTestUtils.setField(util, "maxPacketBytes", 8);
        BusinessException e = assertThrows(BusinessException.class,
                () -> util.decompress(new byte[9], null));
        assertTrue(e.getMessage().contains("超过"), e.getMessage());
        assertEquals(413, e.getCode());
    }

    @Test
    void should_rejectDecompressionBomb() {
        ReflectionTestUtils.setField(util, "maxDecompressedBytes", 16);
        byte[] bomb = gzip("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".getBytes(StandardCharsets.UTF_8));
        BusinessException e = assertThrows(BusinessException.class, () -> util.decompress(bomb, null));
        assertTrue(e.getMessage().contains("解压后超过"), e.getMessage());
        assertEquals(413, e.getCode());
    }

    @Test
    void should_failClosedOnBrokenCompressedPayload() {
        byte[] broken = new byte[]{0x1F, (byte) 0x8B, 0x01, 0x02, 0x03};
        BusinessException e = assertThrows(BusinessException.class, () -> util.decompress(broken, null));
        assertTrue(e.getMessage().contains("解压失败"), e.getMessage());
    }

    private static byte[] gzip(byte[] raw) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gos = new GZIPOutputStream(out)) {
            gos.write(raw);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] raw) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream dos = new DeflaterOutputStream(out)) {
            dos.write(raw);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }
}
