package com.energy.alert.lf;

import com.energy.alert.service.AlertChannelService;
import com.energy.common.observability.BusinessMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 告警 Webhook 通知（站外推送，fire-and-forget）。
 *
 * <p>配置 {@code energy.notify.webhook-url}（空=停用，默认停用）：告警触发后异步 POST
 * JSON 摘要到外部系统（企业微信/钉钉机器人、运维网关等）。请求头带
 * {@code X-Webhook-Secret}（可选配置，供接收方校验来源）。</p>
 *
 * <p>可靠性边界：通知失败<b>不重试、不阻断</b>告警主链路——落库与 SSE 已在链内完成，
 * 站外通知是尽力而为；结果计 energy.notify.webhook{result=success|failed} 供监控。
 * 超时 5s、连接复用（HttpClient 实例级），防止外部系统拖垮冲刷线程。</p>
 */
@Slf4j
@Component
public class WebhookNotifier {

    private final String url;
    private final String secret;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final BusinessMetrics metrics;

    /** 租户级渠道（可选：单测直接 new 本类时为 null，仅走全局 webhook） */
    @Autowired(required = false)
    private AlertChannelService channelService;

    /**
     * 告警/测试通知载荷（全局 webhook 与租户渠道共用同一格式，接收方无需区分来源）。
     */
    public static Map<String, Object> buildPayload(String type, Long tenantId, Long siteId, Long recordId,
                                                   Long ruleId, String level, String metric, Object value,
                                                   String message) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", type);
        payload.put("recordId", recordId);
        payload.put("ruleId", ruleId);
        payload.put("level", level);
        payload.put("metric", metric);
        payload.put("value", value);
        payload.put("message", message);
        payload.put("siteId", siteId);
        payload.put("tenantId", tenantId);
        return payload;
    }

    public WebhookNotifier(
            @Value("${energy.notify.webhook-url:}") String url,
            @Value("${energy.notify.webhook-secret:}") String secret,
            ObjectMapper objectMapper,
            BusinessMetrics metrics) {
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        // 配置非法（缺 scheme/含空格等）启动即降级为停用并留痕，不带病运行（异构复审 P1-6）
        String resolved = url == null || url.isBlank() ? null : url;
        if (resolved != null) {
            try {
                URI.create(resolved);
            } catch (IllegalArgumentException e) {
                log.error("energy.notify.webhook-url 非法，webhook 通知停用: {}", e.getMessage());
                resolved = null;
            }
        }
        this.url = resolved;
        this.secret = secret;
    }

    /** 是否已配置站外通知。 */
    public boolean enabled() {
        return url != null;
    }

    /**
     * 推送告警摘要（异步，任何异常只计数不外抛——通知失败不得中断告警主链路）。
     */
    public void send(Long tenantId, Long siteId, Long recordId, Long ruleId,
                     String level, String metric, Object value, String message) {
        // 租户渠道：与全局 webhook 互不影响（全局未配置时也要推租户渠道）
        if (channelService != null) {
            try {
                channelService.dispatch(tenantId, siteId, recordId, ruleId, level, metric, value, message);
            } catch (Exception e) {
                log.warn("告警租户渠道分发失败: {}", e.getMessage());
            }
        }
        if (url == null) {
            return;
        }
        try {
            Map<String, Object> payload = buildPayload("alert.fired", tenantId, siteId, recordId, ruleId,
                    level, metric, value, message);
            String body = objectMapper.writeValueAsString(payload);
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            if (secret != null && !secret.isBlank()) {
                builder.header("X-Webhook-Secret", secret);
            }
            httpClient.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString())
                    .whenComplete((resp, err) -> {
                        if (err != null) {
                            log.warn("webhook 通知失败: {}", err.getMessage());
                            metrics.notifyWebhook("failed");
                        } else if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                            metrics.notifyWebhook("success");
                        } else {
                            log.warn("webhook 通知返回非 2xx: {}", resp.statusCode());
                            metrics.notifyWebhook("failed");
                        }
                    });
        } catch (Exception e) {
            log.warn("webhook 通知构建/发送失败: {}", e.getMessage());
            metrics.notifyWebhook("failed");
        }
    }
}
