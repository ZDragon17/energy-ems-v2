package com.energy.alert.service;

import com.energy.alert.entity.AlertChannel;
import com.energy.alert.lf.WebhookNotifier;
import com.energy.common.support.BoundedHttpResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 通用 webhook 发送器（现状行为原样迁移为策略实现之一）。
 *
 * <p>结构化 payload + {@code X-Webhook-Secret} 头；2xx 视为成功。
 * 字段集与旧全局 webhook（WebhookNotifier.buildPayload）完全一致：
 * type/recordId/ruleId/level/metric/value/message/siteId/tenantId。</p>
 *
 * <p><b>同步发送</b>（门④R2 major）：test() 需要真实对端结果；dispatch 已在专用
 * 线程池调用，同步 5s 不阻塞告警主链路。指标只在 dispatch 侧记一次（本类不计数，
 * 避免双重计数失真）。</p>
 */
@Slf4j
@Component
public class WebhookChannelSender implements ChannelSender {

    static final Duration DELIVERY_TIMEOUT = Duration.ofSeconds(5);
    static final int MAX_RESPONSE_BYTES = 8192;

    private final HttpClient http;
    private final ObjectMapper objectMapper;

    public WebhookChannelSender(HttpClient http, ObjectMapper objectMapper) {
        this.http = http;
        this.objectMapper = objectMapper;
    }

    @Override
    public String type() {
        return "webhook";
    }

    @Override
    public Map<String, Object> send(AlertChannel channel, URI uri, String text, Map<String, Object> fields) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            Map<String, Object> f = fields == null ? Map.of() : fields;
            Map<String, Object> payload = WebhookNotifier.buildPayload(
                    (String) f.getOrDefault("type", "alert.fired"),
                    channel.getTenantId(),
                    (Long) f.get("siteId"), (Long) f.get("recordId"), (Long) f.get("ruleId"),
                    (String) f.getOrDefault("level", "info"),
                    (String) f.getOrDefault("metric", "alert"),
                    f.get("value"),
                    (String) f.getOrDefault("message", text));
            HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                    .timeout(DELIVERY_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)));
            if (channel.getSecret() != null && !channel.getSecret().isBlank()) {
                b.header("X-Webhook-Secret", channel.getSecret());
            }
            var resp = BoundedHttpResponse.read(http, b.build(), MAX_RESPONSE_BYTES, DELIVERY_TIMEOUT);
            boolean ok = resp.statusCode() >= 200 && resp.statusCode() < 300;
            result.put("ok", ok);
            result.put("status", resp.statusCode());
            result.put("message", ok ? "ok" : "对端返回 HTTP " + resp.statusCode());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result.put("ok", false);
            result.put("status", null);
            result.put("message", "发送被中断");
        } catch (Exception e) {
            log.warn("event=alert.channel.send.failed type=webhook channelId={} cause={}",
                    channel.getId(), e.getClass().getSimpleName());
            result.put("ok", false);
            result.put("status", null);
            result.put("message", "发送失败：" + e.getClass().getSimpleName());
        }
        return result;
    }
}
