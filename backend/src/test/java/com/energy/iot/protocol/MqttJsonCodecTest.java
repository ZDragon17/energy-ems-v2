package com.energy.iot.protocol;

import com.energy.device.decoder.TelemetryFrame;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MqttJsonCodec} 身份与时间戳解析单元测试：
 * topic sn 为准（payload sn 不一致丢弃）、epoch 毫秒/秒、带 Z/偏移 ISO、坏 ts 降级。
 */
class MqttJsonCodecTest {

    private final MqttJsonCodec codec = new MqttJsonCodec();

    private static LocalDateTime ofEpoch(long epoch) {
        return LocalDateTime.ofInstant(Instant.ofEpochSecond(epoch), ZoneId.systemDefault());
    }

    @Test
    @DisplayName("批量帧：payload sn 与 topic 一致保留、不一致丢弃，身份以 topic 为准")
    void should_dropFrame_when_payloadSnMismatchTopic() {
        String payload = "["
                + "{\"sn\":\"SN-A\",\"metric\":\"soc\",\"value\":50,\"ts\":1760000000},"
                + "{\"sn\":\"SN-B\",\"metric\":\"soc\",\"value\":1},"
                + "{\"sn\":\"SN-A\",\"metric\":\"v\",\"value\":2}]";
        List<TelemetryFrame> frames = codec.decode(
                payload.getBytes(), DeviceContext.of("SN-A", "mqtt"));
        assertEquals(2, frames.size(), "不一致帧应被丢弃而非整批失败");
        assertTrue(frames.stream().allMatch(f -> "SN-A".equals(f.sn())));
    }

    @Test
    @DisplayName("topic 解析不出 SN 时以 payload 自述 sn 兜底（网关形态）")
    void should_fallbackToPayloadSn_when_topicSnEmpty() {
        byte[] payload = "{\"sn\":\"SN-X\",\"metric\":\"soc\",\"value\":50}".getBytes();
        List<TelemetryFrame> frames = codec.decode(payload, DeviceContext.of("", "mqtt"));
        assertEquals(1, frames.size());
        assertEquals("SN-X", frames.get(0).sn());
    }

    @Test
    @DisplayName("epoch 秒 / 毫秒数值 ts 均可解析")
    void should_parseEpochSecondsAndMillis() {
        byte[] seconds = "{\"sn\":\"SN-A\",\"metric\":\"v\",\"value\":1,\"ts\":1760000000}".getBytes();
        List<TelemetryFrame> f1 = codec.decode(seconds, DeviceContext.of("SN-A", "mqtt"));
        assertEquals(ofEpoch(1760000000), f1.get(0).ts());

        byte[] millis = "{\"sn\":\"SN-A\",\"metric\":\"v\",\"value\":1,\"ts\":1760000000000}".getBytes();
        List<TelemetryFrame> f2 = codec.decode(millis, DeviceContext.of("SN-A", "mqtt"));
        assertEquals(ofEpoch(1760000000), f2.get(0).ts());
    }

    @Test
    @DisplayName("带 Z / 带偏移的 ISO 字符串 ts 可解析")
    void should_parseIsoWithZoneAndOffset() {
        byte[] z = "{\"sn\":\"SN-A\",\"metric\":\"v\",\"value\":1,\"ts\":\"2026-01-02T03:04:05Z\"}".getBytes();
        TelemetryFrame fz = codec.decode(z, DeviceContext.of("SN-A", "mqtt")).get(0);
        assertEquals(LocalDateTime.ofInstant(Instant.parse("2026-01-02T03:04:05Z"), ZoneId.systemDefault()),
                fz.ts());

        byte[] offset = "{\"sn\":\"SN-A\",\"metric\":\"v\",\"value\":1,\"ts\":\"2026-01-02T11:04:05+08:00\"}".getBytes();
        TelemetryFrame fo = codec.decode(offset, DeviceContext.of("SN-A", "mqtt")).get(0);
        assertEquals(LocalDateTime.ofInstant(
                Instant.parse("2026-01-02T03:04:05Z"), ZoneId.systemDefault()), fo.ts());
    }

    @Test
    @DisplayName("坏时间戳降级为服务器时间且不抛异常拖垮整批")
    void should_degradeBadTsToNow_withoutFailingBatch() {
        String payload = "["
                + "{\"sn\":\"SN-A\",\"metric\":\"v\",\"value\":1,\"ts\":\"not-a-time\"},"
                + "{\"sn\":\"SN-A\",\"metric\":\"v\",\"value\":2,\"ts\":1760000000}]";
        List<TelemetryFrame> frames = codec.decode(payload.getBytes(), DeviceContext.of("SN-A", "mqtt"));
        assertEquals(2, frames.size(), "坏 ts 只降级不丢帧");
        assertNotNull(frames.get(0).ts());
        assertTrue(frames.get(0).ts().isAfter(LocalDateTime.now().minusMinutes(1)),
                "坏 ts 应降级为服务器当前时间");
        assertEquals(ofEpoch(1760000000), frames.get(1).ts());
    }

    @Test
    @DisplayName("无 ts 字段保持旧语义：服务器当前时间")
    void should_useNow_when_tsAbsent() {
        byte[] payload = "{\"sn\":\"SN-A\",\"metric\":\"v\",\"value\":1}".getBytes();
        TelemetryFrame frame = codec.decode(payload, DeviceContext.of("SN-A", "mqtt")).get(0);
        assertNotNull(frame.ts());
        assertEquals(0, BigDecimal.ONE.compareTo(frame.value()));
    }
}
