package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

/**
 * MQTT 设备端压缩上报的云端解压入口。
 *
 * <p>编码识别优先取 topic 第五段（{@code energy/{sn}/telemetry/{start}/gz}），
 * 未带标记时按 magic byte 自动识别 gzip(1f8b) / zlib(78xx)。两级硬上限：
 * 压缩报文本身 {@code max-packet-bytes}，解压后 {@code max-decompressed-bytes}，
 * 流式读取到达上限立即拒绝——压缩炸弹不能把堆打爆。任何解压失败 fail-closed，
 * 绝不把压缩字节当 JSON/RTU 帧交给 codec 猜测。</p>
 */
@Slf4j
@Component
public class PayloadCompressionUtil {

    public enum Encoding { NONE, GZIP, DEFLATE }

    @Value("${mqtt.compression-enabled:true}")
    private boolean enabled;

    @Value("${mqtt.max-packet-bytes:65536}")
    private int maxPacketBytes;

    @Value("${mqtt.max-decompressed-bytes:262144}")
    private int maxDecompressedBytes;

    /** 解压并返回原始 payload；未压缩原样返回。 */
    public byte[] decompress(byte[] payload, String encodingHint) {
        if (payload == null) {
            throw new BusinessException(400, "MQTT payload 为空");
        }
        if (payload.length > maxPacketBytes) {
            throw new BusinessException(413, "MQTT 报文超过 " + maxPacketBytes + " 字节上限: "
                    + payload.length);
        }
        Encoding encoding = resolve(payload, encodingHint);
        if (!enabled || encoding == Encoding.NONE) {
            return payload;
        }
        try (InputStream in = switch (encoding) {
            case GZIP -> new GZIPInputStream(new java.io.ByteArrayInputStream(payload));
            case DEFLATE -> new InflaterInputStream(new java.io.ByteArrayInputStream(payload));
            default -> new java.io.ByteArrayInputStream(payload);
        }) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(payload.length * 4, 8192));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > maxDecompressedBytes) {
                    throw new BusinessException(413, "MQTT 解压后超过 "
                            + maxDecompressedBytes + " 字节上限——拒绝解压炸弹");
                }
                out.write(buf, 0, n);
            }
            byte[] result = out.toByteArray();
            log.debug("mqtt payload decompressed: encoding={}, compressed={}, raw={}",
                    encoding, payload.length, result.length);
            return result;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(400, "MQTT payload 解压失败（encoding=" + encoding + "）");
        }
    }

    /** 编码识别：显式标记优先，其次 magic byte；无法识别按未压缩处理。 */
    public Encoding resolve(byte[] payload, String hint) {
        if (hint != null) {
            String h = hint.trim().toLowerCase(java.util.Locale.ROOT);
            if ("gz".equals(h) || "gzip".equals(h)) {
                return Encoding.GZIP;
            }
            if ("def".equals(h) || "deflate".equals(h) || "zlib".equals(h)) {
                return Encoding.DEFLATE;
            }
        }
        if (payload != null && payload.length >= 2) {
            int b0 = payload[0] & 0xFF;
            int b1 = payload[1] & 0xFF;
            if (b0 == 0x1F && b1 == 0x8B) {
                return Encoding.GZIP;
            }
            // 复审 3.3：按 zlib 规范 CMF/FLG 校验，而非只认 4 种 FLG 取值——
            // CM=8（低 4 位）、CINFO<=7（高 4 位，窗口≤32K）、(CMF<<8|FLG)%31==0（FCHECK）。
            // 漏判合法 zlib 流会 fail-closed 丢弃，属兼容性问题。
            if ((b0 & 0x0F) == 0x08 && (b0 >>> 4) <= 7 && ((b0 << 8) | b1) % 31 == 0) {
                return Encoding.DEFLATE;
            }
        }
        return Encoding.NONE;
    }
}
