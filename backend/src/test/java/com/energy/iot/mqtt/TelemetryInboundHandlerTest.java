package com.energy.iot.mqtt;

import com.energy.common.observability.BusinessMetrics;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.service.TelemetryService;
import com.energy.iot.bus.TelemetryBusPublisher;
import com.energy.iot.protocol.Iec104Codec;
import com.energy.iot.protocol.MqttJsonCodec;
import com.energy.iot.protocol.ProtocolCodec;
import com.energy.iot.protocol.ProtocolRegistry;
import com.energy.iot.simulator.TelemetrySimulator;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.support.MessageBuilder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MQTT 入站协议分流：证明 iec104 二进制帧会经 ProtocolRegistry 路由到
 * Iec104Codec 解码后落库，而非被当作 JSON / modbus 静默吞掉。
 *
 * <p>不加载 Spring 上下文，纯 Mockito 覆盖 handleMessage 全链路；
 * 帧来自生产代码 {@link TelemetrySimulator#buildIec104Frame}，避免测试
 * 自己拼一个「刚好能过」的假报文。</p>
 */
class TelemetryInboundHandlerTest {

    private final TelemetryService telemetryService = mock(TelemetryService.class);
    private final ProtocolRegistry registry = new ProtocolRegistry(List.<ProtocolCodec>of(
            new Iec104Codec(), new MqttJsonCodec()));
    private final BusinessMetrics metrics = mock(BusinessMetrics.class);

    @SuppressWarnings("unchecked")
    private TelemetryInboundHandler handler(DeviceProtocolCache cache) {
        ObjectProvider<TelemetryBusPublisher> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null); // 总线关闭 → 直连落库
        return new TelemetryInboundHandler(telemetryService, registry, cache, metrics, provider);
    }

    @Test
    void iec104BinaryFrameRoutesToCodecAndReportsTwoMetrics() {
        DeviceProtocolCache cache = mock(DeviceProtocolCache.class);
        when(cache.identityOf("snIec104")).thenReturn(
                new DeviceProtocolCache.DeviceIdentity("iec104", 5L));

        handler(cache).handleMessage(MessageBuilder
                .withPayload(TelemetrySimulator.buildIec104Frame(0, 25.5f, 30.0f))
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "energy/snIec104/telemetry")
                .build());

        ArgumentCaptor<TelemetryReportRequest> captor =
                ArgumentCaptor.forClass(TelemetryReportRequest.class);
        verify(telemetryService, times(2)).report(captor.capture());
        List<TelemetryReportRequest> reqs = captor.getAllValues();
        assertEquals("snIec104", reqs.get(0).getSn());
        assertEquals("pvPower", reqs.get(0).getMetric());
        assertEquals(0, new BigDecimal("25.5").compareTo(reqs.get(0).getValue()));
        assertEquals("temperature", reqs.get(1).getMetric());
        assertEquals(0, new BigDecimal("30").compareTo(reqs.get(1).getValue()));
        verify(metrics).mqttInboundReceived();
    }

    @Test
    void unknownProtocolFallsBackToMqttJson() {
        DeviceProtocolCache cache = mock(DeviceProtocolCache.class);
        when(cache.identityOf("snJson")).thenReturn(null);
        byte[] json = "{\"sn\":\"snJson\",\"metric\":\"pvPower\",\"value\":12.3}"
                .getBytes(StandardCharsets.UTF_8);

        handler(cache).handleMessage(MessageBuilder.withPayload(json)
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "energy/snJson/telemetry")
                .build());

        ArgumentCaptor<TelemetryReportRequest> captor =
                ArgumentCaptor.forClass(TelemetryReportRequest.class);
        verify(telemetryService, times(1)).report(captor.capture());
        assertEquals("snJson", captor.getValue().getSn());
        assertEquals("pvPower", captor.getValue().getMetric());
    }

    @Test
    void binaryFrameFromUnknownProtocolIsNotSilentlyIngested() {
        DeviceProtocolCache cache = mock(DeviceProtocolCache.class);
        when(cache.identityOf("snOrphan")).thenReturn(null);

        handler(cache).handleMessage(MessageBuilder
                .withPayload(TelemetrySimulator.buildIec104Frame(0, 25.5f, 30.0f))
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "energy/snOrphan/telemetry")
                .build());

        // 未登记 iec104 的设备不会被误解码：异常只记日志，不产生任何落库
        verify(telemetryService, never()).report(any(TelemetryReportRequest.class));
    }
}
