package com.energy.alert.service;

import com.energy.alert.entity.AlertChannel;
import com.energy.common.support.BoundedHttpResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * IM 群机器人发送器：企业微信 / 钉钉 / 飞书。
 *
 * <p>三者均为「POST JSON 到群机器人 webhook 地址」的公开协议，无需账号体系：
 * <ul>
 *   <li>企业微信 wechat_work：{@code {"msgtype":"markdown","markdown":{"content":...}}}，
 *       2xx 且 body errcode=0 视为成功；不支持加签。</li>
 *   <li>钉钉 dingtalk：{@code {"msgtype":"markdown","markdown":{"title":..,"text":..}}}；
 *       secret 列复用为加签密钥——timestamp + "\n" + secret 的 HmacSHA256-base64-urlEncode
 *       作 {@code &timestamp=&sign=} 查询参数（官方自定义机器人安全设置「加签」）。</li>
 *   <li>飞书 feishu：{@code {"msg_type":"text","content":{"text":...}}}，body code=0 视为成功。</li>
 * </ul>
 * 统一 5s 超时、OutboundUrlGuard 由调用方先行校验、异常吞掉返回 ok=false。</p>
 */
@Component
public class ImRobotChannelSender implements ChannelSender {

    private final HttpClient http;
    private final ObjectMapper objectMapper;
    private final String type;

    /** 组件扫描实例（默认 wechat_work；dingtalk/feishu 由注册表显式注册） */
    @Autowired
    public ImRobotChannelSender(HttpClient http, ObjectMapper objectMapper) {
        this(http, objectMapper, "wechat_work");
    }

    /** 注册表按类型各建一个实例 */
    public ImRobotChannelSender(HttpClient http, ObjectMapper objectMapper, String type) {
        this.http = http;
        this.objectMapper = objectMapper;
        this.type = type;
    }

    @Override
    public String type() {
        return type;
    }

    @Override
    public Map<String, Object> send(AlertChannel channel, URI uri, String text, Map<String, Object> fields) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            URI target = uri;
            boolean signed = false;
            if ("dingtalk".equals(type) && channel.getSecret() != null && !channel.getSecret().isBlank()) {
                target = dingtalkSignedUri(uri, channel.getSecret());
                signed = true;
            }
            String body = buildBody(type, text);
            HttpRequest req = HttpRequest.newBuilder(target)
                    .timeout(WebhookChannelSender.DELIVERY_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            var resp = BoundedHttpResponse.read(http, req,
                    WebhookChannelSender.MAX_RESPONSE_BYTES, WebhookChannelSender.DELIVERY_TIMEOUT);
            boolean ok = resp.statusCode() >= 200 && resp.statusCode() < 300 && bodyOk(resp.body());
            result.put("ok", ok);
            result.put("status", resp.statusCode());
            result.put("message", ok ? "ok" + (signed ? " (signed)" : "")
                    : "机器人未确认送达（HTTP " + resp.statusCode() + "）");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result.put("ok", false);
            result.put("status", null);
            result.put("message", "发送被中断");
        } catch (Exception e) {
            result.put("ok", false);
            result.put("status", null);
            result.put("message", "发送失败：" + e.getClass().getSimpleName());
        }
        return result;
    }

    /** 钉钉加签：timestamp&sign 追加到 webhook 查询参数（官方算法）。
     *  门④major：不得经多参数 URI 构造器——它会把已编码的 % 再转义成 %25（sign 必坏），
     *  用字符串拼接后 URI.create 整体解析。 */
    static URI dingtalkSignedUri(URI uri, String secret) throws Exception {
        long timestamp = System.currentTimeMillis();
        String stringToSign = timestamp + "\n" + secret;
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] signData = mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8));
        String sign = URLEncoder.encode(java.util.Base64.getEncoder().encodeToString(signData), StandardCharsets.UTF_8);
        String query = uri.getRawQuery();
        String separator = query == null ? "?" : query.isEmpty() ? "" : "&";
        String target = uri.toASCIIString().split("#", 2)[0];
        return URI.create(target + separator + "timestamp=" + timestamp + "&sign=" + sign);
    }

    private String buildBody(String type, String text) throws com.fasterxml.jackson.core.JsonProcessingException {
        var payload = switch (type) {
            case "wechat_work" -> Map.of("msgtype", "markdown", "markdown", Map.of("content", text));
            case "dingtalk" -> Map.of("msgtype", "markdown", "markdown",
                    Map.of("title", text.split("\n", 2)[0], "text", text));
            default -> Map.of("msg_type", "text", "content", Map.of("text", text));
        };
        return objectMapper.writeValueAsString(payload);
    }

    private boolean bodyOk(byte[] body) throws java.io.IOException {
        var node = objectMapper.readTree(body);
        if (node == null) return false;
        var code = node.path("feishu".equals(type) ? "code" : "errcode");
        return code.isIntegralNumber() && code.bigIntegerValue().signum() == 0;
    }
}
