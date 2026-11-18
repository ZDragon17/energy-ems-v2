package com.energy.common.observability.logdiag;

import com.energy.common.exception.BusinessException;
import com.energy.common.security.OutboundUrlGuard;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

/**
 * 企业微信机器人 webhook 出口；通用接收方需接受相同的 markdown/text JSON 格式。
 *
 * <p>仅接收服务端生成的摘要，不转发原始日志消息或堆栈。默认禁止本机/内网目标，
 * 禁用重定向，连接超时 3s、包含响应体读取的发送超时 5s。消息内容按企业微信的
 * UTF-8 字节上限截断，回执最多读取 8 KiB；HTTP 2xx 中的非零 errcode 仍视为失败。
 * 未提供 errcode 的通用 webhook 按 HTTP 状态判断，不实现钉钉协议。</p>
 */
@Component
public class WebhookLogDiagEgress implements LogDiagEgress {

    private static final Logger log = LoggerFactory.getLogger(WebhookLogDiagEgress.class);
    private static final int MAX_RESPONSE_BYTES = 8192;
    private static final String TRUNCATED = "\n\n[摘要已截断]";

    private final LogDiagProperties props;
    private final OutboundUrlGuard urlGuard;
    private final ObjectMapper objectMapper;
    private final String url;
    private final String secret;
    private final String format;
    private final HttpClient client;

    public WebhookLogDiagEgress(LogDiagProperties props, OutboundUrlGuard urlGuard, ObjectMapper objectMapper,
                                @Value("${energy.logdiag.egress.webhook-url:}") String url,
                                @Value("${energy.logdiag.egress.webhook-secret:}") String secret,
                                @Value("${energy.logdiag.egress.format:markdown}") String format) {
        this.props = props;
        this.urlGuard = urlGuard;
        this.objectMapper = objectMapper;
        this.url = url == null || url.isBlank() ? null : url.trim();
        this.secret = secret;
        this.format = format == null || format.isBlank() ? "markdown" : format.trim().toLowerCase(Locale.ROOT);
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public String name() { return "webhook"; }

    @Override
    public boolean enabled() { return props.isEgressEnabled() && url != null; }

    @Override
    public Map<String, Object> send(String title, String summary) {
        if (!props.isEgressEnabled()) {
            throw new BusinessException(503, "日志诊断出口未启用（需配置 energy.logdiag.egress-enabled=true）");
        }
        if (url == null) {
            throw new BusinessException(400, "未配置日志诊断 webhook 地址");
        }
        if (!"markdown".equals(format) && !"text".equals(format)) {
            throw new BusinessException(500, "日志诊断 webhook 格式仅支持 markdown/text");
        }
        URI target;
        try {
            target = urlGuard.assertAllowed(url); // 每次发送前校验，缓解 DNS 重绑定
        } catch (RuntimeException e) {
            // 守卫或 URI 解析异常也不能把含 token 的配置地址带进日志/回包。
            throw new BusinessException(400, "日志诊断 webhook 目标地址不允许");
        }
        String heading = title == null || title.isBlank() ? "日志诊断" : title;
        String content = ("markdown".equals(format) ? "## " : "") + heading + "\n\n"
                + (summary == null ? "" : summary);
        content = boundContent(content, "text".equals(format) ? 2048 : 4096);
        Map<String, Object> payload = Map.of("msgtype", format, format, Map.of("content", content));
        CompletableFuture<HttpResponse<byte[]>> pending = null;
        try {
            String body = objectMapper.writeValueAsString(payload);
            HttpRequest.Builder builder = HttpRequest.newBuilder(target)
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (secret != null && !secret.isBlank()) builder.header("X-Webhook-Secret", secret);
            pending = client.sendAsync(builder.build(), info -> new BoundedBodySubscriber());
            // BodyHandlers.ofInputStream 的返回早于读完响应体；在这里约束整个发送过程。
            HttpResponse<byte[]> resp = pending.get(5, TimeUnit.SECONDS);
            boolean httpOk = resp.statusCode() >= 200 && resp.statusCode() < 300;
            String failure = httpOk ? responseFailure(resp.body()) : "webhook 返回非 2xx";
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", failure == null);
            out.put("status", resp.statusCode());
            out.put("egress", name());
            if (failure != null) out.put("message", failure);
            return out;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(500, "日志诊断 webhook 发送被中断");
        } catch (Exception e) {
            // 不记录异常消息、cause 或 throwable：HTTP 客户端异常可能包含完整 URL/密钥。
            log.warn("event=logdiag.webhook.send.failed reason={}", e.getClass().getSimpleName());
            throw new BusinessException(502, "日志诊断 webhook 发送失败");
        } finally {
            if (pending != null) pending.cancel(true);
        }
    }

    /** 不回显远端 body/errmsg；普通文本或空响应是通用 webhook 的合法回执。 */
    private String responseFailure(byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8).strip();
        if (text.isEmpty()) return null;
        JsonNode result;
        try {
            result = objectMapper.readTree(text);
        } catch (JsonProcessingException e) {
            return text.startsWith("{") || text.startsWith("[") ? "webhook 响应格式无效" : null;
        }
        if (result == null || !result.isObject() || !result.has("errcode")) return null;
        JsonNode errcode = result.get("errcode");
        return errcode.isIntegralNumber() && errcode.bigIntegerValue().signum() == 0
                ? null : "webhook 返回失败 errcode";
    }

    /** 按码点切分 UTF-8，不拆代理对，也不把密钥占位符截成半段。 */
    private static String boundContent(String content, int maxBytes) {
        if (content.getBytes(StandardCharsets.UTF_8).length <= maxBytes) return content;
        int budget = maxBytes - TRUNCATED.getBytes(StandardCharsets.UTF_8).length;
        int end = 0;
        int used = 0;
        while (end < content.length()) {
            int cp = content.codePointAt(end);
            int bytes = cp <= 0x7f ? 1 : cp <= 0x7ff ? 2 : cp <= 0xffff ? 3 : 4;
            // Java 的 UTF-8 编码器用一个 '?' 替代未配对的代理字符。
            if (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE) bytes = 1;
            if (used + bytes > budget) break;
            used += bytes;
            end += Character.charCount(cp);
        }
        int placeholder = content.lastIndexOf("{{SECRET_", end);
        if (placeholder >= 0) {
            int close = content.indexOf("}}", placeholder);
            if (close < 0 || close + 2 > end) end = placeholder;
        }
        return content.substring(0, end) + TRUNCATED;
    }

    /** 在 HTTP 流到达时计数并取消超限响应，不先把整个响应载入内存。 */
    private static final class BoundedBodySubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override
        public CompletionStage<byte[]> getBody() { return body; }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (body.isDone()) return;
            for (ByteBuffer buffer : buffers) {
                if (buffer.remaining() > MAX_RESPONSE_BYTES - bytes.size()) {
                    subscription.cancel();
                    body.completeExceptionally(new IOException("webhook response exceeds byte limit"));
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable throwable) { body.completeExceptionally(throwable); }

        @Override
        public void onComplete() { body.complete(bytes.toByteArray()); }
    }
}
