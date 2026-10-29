package com.energy.device.decoder;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * {@link MqttProtocolDecoder} 单元测试。
 *
 * <p>覆盖：合法 JSON 解码出 sn/metric/value；非法 JSON 抛 {@link BusinessException}。</p>
 */
class MqttProtocolDecoderTest {

    private final MqttProtocolDecoder decoder = new MqttProtocolDecoder();

    @Test
    @DisplayName("合法 JSON {sn:SN001,metric:soc,value:85.5} 解码正确")
    void should_decodeCorrectly_when_validJson() {
        String body = "{\"sn\":\"SN001\",\"metric\":\"soc\",\"value\":85.5}";
        TelemetryFrame frame = decoder.decode(body.getBytes(StandardCharsets.UTF_8));

        assertNotNull(frame);
        assertEquals("SN001", frame.sn());
        assertEquals("soc", frame.metric());
        assertEquals(0, new java.math.BigDecimal("85.5").compareTo(frame.value()));
    }

    @Test
    @DisplayName("非法 JSON 报文抛 BusinessException")
    void should_throw_when_invalidJson() {
        byte[] bad = "{not-json-".getBytes(StandardCharsets.UTF_8);
        assertThrows(BusinessException.class, () -> decoder.decode(bad));
    }

    @Test
    @DisplayName("缺少 sn/metric 字段抛 BusinessException")
    void should_throw_when_missingSnOrMetric() {
        String body = "{\"value\":12.3}";
        assertThrows(BusinessException.class,
                () -> decoder.decode(body.getBytes(StandardCharsets.UTF_8)));
    }
}
