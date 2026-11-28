package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.thingmodel.ThingPointMapFacade;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** MQTT 紧凑短码帧：物模型 code → metric 还原、缺省 ts、fail-closed。 */
class MqttCompactFrameTest {

    private MqttJsonCodec codec;
    private ThingPointMapFacade facade;

    @BeforeEach
    void setUp() {
        codec = new MqttJsonCodec();
        facade = mock(ThingPointMapFacade.class);
        codec.setPointMapFacade(facade);
        when(facade.metricOf(5L, "P")).thenReturn("activePower");
        when(facade.metricOf(5L, "HZ")).thenReturn("gridFrequency");
    }

    @Test
    void should_decodeCompactArrayByShortCodes() {
        byte[] payload = "[[\"P\",8560,1764000000000],[\"HZ\",50.02]]"
                .getBytes(StandardCharsets.UTF_8);
        List<TelemetryFrame> frames = codec.decode(payload,
                DeviceContext.of("SN-COMPACT", "mqtt", null, null, 5L));
        assertEquals(2, frames.size());
        assertEquals("activePower", frames.get(0).metric());
        assertEquals(0, new java.math.BigDecimal("8560").compareTo(frames.get(0).value()));
        assertEquals("gridFrequency", frames.get(1).metric());
        assertEquals(0, new java.math.BigDecimal("50.02").compareTo(frames.get(1).value()));
        assertTrue(frames.get(1).ts() != null, "缺省 ts 应降级为服务器时间");
    }

    @Test
    void should_skipUnknownShortCodeWithoutGuessing() {
        byte[] payload = "[[\"UNKNOWN\",123]]".getBytes(StandardCharsets.UTF_8);
        List<TelemetryFrame> frames = codec.decode(payload,
                DeviceContext.of("SN-COMPACT", "mqtt", null, null, 5L));
        assertTrue(frames.isEmpty(), "未知短码必须跳过，不能猜指标");
    }

    @Test
    void should_rejectCompactFrameWithoutProductId() {
        byte[] payload = "[[\"P\",8560]]".getBytes(StandardCharsets.UTF_8);
        BusinessException e = assertThrows(BusinessException.class,
                () -> codec.decode(payload, DeviceContext.of("SN-COMPACT", "mqtt", null, null, null)));
        assertTrue(e.getMessage().contains("productId"), e.getMessage());
    }

    @Test
    void should_rejectCompactFrameWithoutSnInTopic() {
        byte[] payload = "[[\"P\",8560]]".getBytes(StandardCharsets.UTF_8);
        BusinessException e = assertThrows(BusinessException.class,
                () -> codec.decode(payload, DeviceContext.of("", "mqtt", null, null, 5L)));
        assertTrue(e.getMessage().contains("SN"), e.getMessage());
    }

    @Test
    void malformedReadingDoesNotDiscardOtherFrames() {
        byte[] payload = "[[\"P\",\"invalid\"],[\"HZ\",50.02]]".getBytes(StandardCharsets.UTF_8);
        List<TelemetryFrame> frames = codec.decode(payload,
                DeviceContext.of("SN-COMPACT", "mqtt", null, null, 5L));
        assertEquals(1, frames.size());
        assertEquals("gridFrequency", frames.getFirst().metric());
    }

    @Test
    void should_keepLegacyObjectArrayWorking() {
        byte[] payload = "[{\"sn\":\"SN-COMPACT\",\"metric\":\"activePower\",\"value\":8560}]"
                .getBytes(StandardCharsets.UTF_8);
        List<TelemetryFrame> frames = codec.decode(payload,
                DeviceContext.of("SN-COMPACT", "mqtt", null, null, null));
        assertEquals(1, frames.size());
        assertEquals("activePower", frames.get(0).metric());
        assertTrue(frames.get(0).ts() != null, "旧格式缺省 ts 仍降级为服务器时间");
    }
}
