package com.energy.iot.mqtt;

import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.service.TelemetryService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.MessagingException;
import org.springframework.stereotype.Component;

/**
 * MQTT 遥测入站处理器。
 *
 * <p>订阅 {@code energy/+/telemetry}，把 payload JSON
 * {@code {sn, metric, value, ts}} 反序列化为
 * {@link TelemetryReportRequest} 后调用 {@link TelemetryService#report} 落库。</p>
 *
 * <p>任何异常都只记日志，不向外抛，避免影响 MQTT 容器线程。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TelemetryInboundHandler implements MessageHandler {

    private final TelemetryService telemetryService;
    private final ObjectMapper objectMapper;

    /**
     * 处理一帧 MQTT 遥测消息。
     *
     * @param message Spring Integration 消息，payload 为 JSON 字符串
     * @throws MessagingException 不会向外抛出，所有异常已被捕获
     */
    @Override
    public void handleMessage(Message<?> message) throws MessagingException {
        Object payload = message.getPayload();
        if (payload == null) {
            log.warn("mqtt inbound payload is null, ignore");
            return;
        }
        String json = payload instanceof String s ? s : payload.toString();
        try {
            TelemetryReportRequest req = objectMapper.readValue(json, TelemetryReportRequest.class);
            log.debug("mqtt telemetry received: sn={} metric={} value={}",
                    req.getSn(), req.getMetric(), req.getValue());
            telemetryService.report(req);
        } catch (Exception e) {
            log.error("handle mqtt telemetry failed, payload={}", json, e);
        }
    }
}
