package com.energy.iot.mqtt;

import com.energy.common.observability.BusinessMetrics;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.service.TelemetryService;
import com.energy.iot.bus.TelemetryBusPublisher;
import com.energy.iot.protocol.DeviceContext;
import com.energy.iot.protocol.ProtocolCodec;
import com.energy.iot.protocol.ProtocolRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.MessagingException;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * MQTT 遥测入站处理器。
 *
 * <p>订阅 {@code energy/+/telemetry}。M2.1 起不再写死 JSON 反序列化，
 * 而是经 {@link ProtocolRegistry} 按设备协议路由到对应 {@link ProtocolCodec}：
 * topic 段解析出 SN 与协议（SN 缓存未命中时按 payload 自述协议兜底），
 * 支持同一 MQTT 通道接入 Modbus 网关等二进制协议报文。</p>
 *
 * <p>任何异常都只记日志，不向外抛，避免影响 MQTT 容器线程。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TelemetryInboundHandler implements MessageHandler {

    private final TelemetryService telemetryService;
    private final ProtocolRegistry protocolRegistry;
    private final DeviceProtocolCache deviceProtocolCache;
    private final BusinessMetrics metrics;

    /** 消息总线发布器（energy.bus.enabled=true 时注入；关闭时为 null → 直连落库） */
    private final ObjectProvider<TelemetryBusPublisher> busPublisherProvider;

    /**
     * 共享订阅组名（v4.1 §3）：非空 = 多实例共享订阅部署。IEC104 会话序号状态
     * 在解码层，$share 随机散帧会打乱同 SN 帧的实例亲和——含 IEC104 设备 +
     * 共享订阅的组合打 WARN（该部署不在双实例放行范围，见 HORIZONTAL-SCALE-PLAN §7）。
     */
    @Value("${mqtt.share-group:}")
    private String shareGroup;

    private final java.util.concurrent.atomic.AtomicBoolean sharedIec104Warning = new java.util.concurrent.atomic.AtomicBoolean();

    @jakarta.annotation.PostConstruct
    void warnIec104UnderShare() {
        if (shareGroup == null || shareGroup.isBlank()) {
            return;
        }
        try {
            if (deviceProtocolCache.hasIec104Devices()) {
                log.warn("IEC104 设备 + MQTT 共享订阅（share-group={}）并存：IEC104 会话序号"
                        + "依赖同 SN 帧亲和，该部署不在双实例放行范围——须单一 MQTT 入口实例"
                        + "（HORIZONTAL-SCALE-PLAN §7）", shareGroup);
            }
        } catch (Exception e) {
            log.debug("iec104 share-subscription self-check skipped: {}", e.getMessage());
        }
    }

    /**
     * 处理一帧 MQTT 遥测消息。
     *
     * @param message Spring Integration 消息，payload 为 JSON 字符串或二进制帧
     * @throws MessagingException 不会向外抛出，所有异常已被捕获
     */
    @Override
    public void handleMessage(Message<?> message) throws MessagingException {
        Object payload = message.getPayload();
        if (payload == null) {
            log.warn("mqtt inbound payload is null, ignore");
            return;
        }
        byte[] bytes = toBytes(payload);
        String topic = message.getHeaders().get(MqttHeaders.RECEIVED_TOPIC, String.class);
        metrics.mqttInboundReceived();
        try {
            String sn = snFromTopic(topic);
            DeviceProtocolCache.DeviceIdentity identity = deviceProtocolCache.identityOf(sn);
            if (identity != null && "iec104".equalsIgnoreCase(identity.protocol())
                    && shareGroup != null && !shareGroup.isBlank()) {
                if (sharedIec104Warning.compareAndSet(false, true)) {
                    log.warn("event=mqtt.iec104.share.unsupported IEC104 报文须由独立 MQTT 入口处理");
                }
                return;
            }
            DeviceContext ctx = identity == null
                    ? DeviceContext.of(sn, null)
                    : DeviceContext.of(sn, identity.protocol(), null, null, identity.productId());
            reportFrames(decodeFrames(bytes, ctx));
        } catch (Exception e) {
            log.error("handle mqtt telemetry failed, topic={}, payloadBytes={}",
                    topic, bytes.length, e);
        }
    }

    /**
     * 遥测落库入口：总线启用时优先经 Kafka 发布（削峰解耦），发布失败仅对
     * 未发布的余量回退直连（已入 Kafka 的帧直连会双写双计）；
     * 总线关闭时保持历史直连行为。
     */
    private void reportFrames(List<TelemetryFrame> frames) {
        TelemetryBusPublisher publisher = busPublisherProvider.getIfAvailable();
        if (publisher != null) {
            int published = publisher.publishAll(frames);
            if (published == frames.size()) {
                return;
            }
            log.warn("telemetry bus unavailable, fallback to direct report for remaining frames={}",
                    frames.size() - published);
            for (TelemetryFrame frame : frames.subList(published, frames.size())) {
                telemetryService.report(toRequest(frame));
            }
            return;
        }
        for (TelemetryFrame frame : frames) {
            telemetryService.report(toRequest(frame));
        }
    }

    /**
     * 按设备协议解码报文为遥测帧列表；设备协议未知时先试 mqtt JSON
     * （现网设备主力协议），失败再按报文形态探测 modbus。
     */
    private List<TelemetryFrame> decodeFrames(byte[] bytes, DeviceContext ctx) {
        String protocol = ctx.protocol();
        if (protocol != null && protocolRegistry.find(protocol).isPresent()) {
            return decodeWith(protocol, bytes, ctx);
        }
        // 协议未知：mqtt JSON 自带 sn/metric，优先尝试；二进制则探测 modbus
        ProtocolCodec mqttCodec = protocolRegistry.find("mqtt").orElse(null);
        if (mqttCodec != null && mqttCodec.validate(bytes)) {
            return mqttCodec.decode(bytes, ctx);
        }
        ProtocolCodec modbusCodec = protocolRegistry.find("modbus").orElse(null);
        if (modbusCodec != null && modbusCodec.validate(bytes)) {
            return modbusCodec.decode(bytes, ctx);
        }
        throw new com.energy.common.exception.BusinessException(
                "无法识别遥测报文: sn=" + ctx.sn() + " bytes=" + bytes.length);
    }

    private List<TelemetryFrame> decodeWith(String protocol, byte[] bytes, DeviceContext ctx) {
        ProtocolCodec codec = protocolRegistry.mustGet(protocol);
        if (!codec.validate(bytes)) {
            throw new com.energy.common.exception.BusinessException(
                    protocol + " 报文校验失败: sn=" + ctx.sn());
        }
        return codec.decode(bytes, ctx);
    }

    private TelemetryReportRequest toRequest(TelemetryFrame frame) {
        TelemetryReportRequest req = new TelemetryReportRequest();
        req.setSn(frame.sn());
        req.setMetric(frame.metric());
        req.setValue(frame.value());
        if (frame.ts() != null) {
            req.setTs(frame.ts().toString());
        }
        return req;
    }

    /** topic energy/{sn}/telemetry 取 SN；解析不出返回空串（decode 层兜底） */
    private String snFromTopic(String topic) {
        if (topic == null) {
            return "";
        }
        String[] parts = topic.split("/");
        return parts.length >= 2 ? parts[1] : "";
    }

    private byte[] toBytes(Object payload) {
        if (payload instanceof byte[] b) {
            return b;
        }
        return payload.toString().getBytes(StandardCharsets.UTF_8);
    }
}
