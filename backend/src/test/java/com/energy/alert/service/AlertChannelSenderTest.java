package com.energy.alert.service;

import com.energy.alert.entity.AlertChannel;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 门④复审修复的回归锁定（UT 级，不出网）：
 * <ol>
 *   <li>blocker：AlertChannelService 以 List&lt;ChannelSender&gt; 自建 type→sender 映射，
 *       5 个类型全部可解析（Map 注入按 bean 名作 key 的缺陷已消除）；</li>
 *   <li>钉钉加签 URI：sign 只被编码一次（多参数 URI 构造器会二次转义成 %253D）；</li>
 *   <li>webhook payload 携带结构化字段（与旧全局 webhook 字段集一致）；</li>
 *   <li>邮件占位实现如实报告：send=false、isOperational=false。</li>
 * </ol>
 */
class AlertChannelSenderTest {

    @Test
    void serviceResolvesAllFiveTypesFromSenderList() {
        // 与 Spring 装配同构：List 注入（含注册表双实例）→ 服务内按 type() 建映射
        var objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var http = java.net.http.HttpClient.newHttpClient();
        var metrics = new com.energy.common.observability.BusinessMetrics(
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        var email = new LoggingEmailSender("");
        var emailChannel = new EmailChannelSender(email, objectMapper);
        var webhook = new WebhookChannelSender(http, objectMapper);
        var service = new AlertChannelService(null, null, objectMapper, metrics, emailChannel, email,
                List.of(webhook, emailChannel,
                        new ImRobotChannelSender(http, objectMapper, "wechat_work"),
                        new ImRobotChannelSender(http, objectMapper, "dingtalk"),
                        new ImRobotChannelSender(http, objectMapper, "feishu")));

        for (String type : List.of("webhook", "email", "wechat_work", "dingtalk", "feishu")) {
            var sender = senderOf(service, type);
            assertEquals(type, sender.type(),
                    "type=" + type + " 应解析到对应发送器（门④blocker）");
        }
    }

    /**
     * 门④R3 major 补强：dispatch 对全空结构化字段（siteId/recordId/ruleId/value/message
     * 全 null）不得抛异常（R2 曾用 Map.of 遇 null NPE）。用 Mockito stub mapper
     * 返回一个启用渠道，走完整 fields 构造路径；发送器抛错也会被 dispatch 捕获，
     * 所以本用例焦点是 fields 构造本身的 null 容忍。
     */
    @Test
    void dispatchToleratesFullyNullFields() {
        var objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var metrics = new com.energy.common.observability.BusinessMetrics(
                new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
        var email = new LoggingEmailSender("");
        var emailChannel = new EmailChannelSender(email, objectMapper);

        AlertChannel channel = new AlertChannel();
        channel.setId(1L);
        channel.setTenantId(1L);
        channel.setType("webhook");
        // UT 级隔离约定：不出网。指向本机保留端口（听一行注释即可，不必真的监听）——
        // 若 minLevel 过滤意外放行，HttpClient 会立即 connection refused 而不是向外发真实请求。
        channel.setUrl("http://127.0.0.1:9/hook");
        channel.setEnabled(1);
        channel.setMinLevel("info");

        var mapper = org.mockito.Mockito.mock(com.energy.alert.mapper.AlertChannelMapper.class);
        org.mockito.Mockito.when(mapper.selectList(org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.List.of(channel));

        var service = new AlertChannelService(mapper, null, objectMapper, metrics, emailChannel, email,
                List.of(new WebhookChannelSender(java.net.http.HttpClient.newHttpClient(), objectMapper)));
        assertDoesNotThrow(() -> service.dispatch(1L, null, null, null, null, null, null, null));
    }

    private ChannelSender senderOf(AlertChannelService service, String type) {
        try {
            var field = AlertChannelService.class.getDeclaredField("senders");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<String, ChannelSender> map = (Map<String, ChannelSender>) field.get(service);
            ChannelSender s = map.get(type);
            if (s == null) {
                throw new AssertionError("type=" + type + " 无发送器（门④blocker 复发）");
            }
            return s;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void dingtalkSignIsEncodedExactlyOnce() throws Exception {
        // 官方机器人 webhook 带已有 query（access_token）
        URI base = URI.create("https://oapi.dingtalk.com/robot/send?access_token=abc123");
        URI signed = ImRobotChannelSender.dingtalkSignedUri(base, "SECtest");
        String q = signed.getRawQuery();
        assertTrue(q.contains("access_token=abc123"), "原 query 保留");
        assertTrue(q.contains("timestamp="), "追加 timestamp");
        String sign = q.substring(q.indexOf("sign=") + 5);
        // base64 的 = 编码为 %3D；多参数构造器会再转义成 %253D（errcode 310000）
        assertTrue(sign.contains("%3D") || !sign.contains("="), "sign 应保留单次编码");
        assertFalse(signed.getRawQuery().contains("%253D"), "sign 不得被双重编码（门④major）");
        // 无 query 的地址
        URI bare = URI.create("https://oapi.dingtalk.com/robot/send");
        URI signed2 = ImRobotChannelSender.dingtalkSignedUri(bare, "SECtest");
        assertTrue(signed2.getRawQuery().contains("timestamp="));
        assertEquals("oapi.dingtalk.com", signed2.getHost());
    }

    @Test
    void loggingEmailSenderReportsHonestFailure() {
        LoggingEmailSender sender = new LoggingEmailSender("");
        assertFalse(sender.send(List.of("a@example.com"), "s", "b"), "占位实现不得报成功（门④major）");
        assertFalse(sender.isOperational(), "未接线时 isOperational=false");
        assertTrue(new LoggingEmailSender("smtp.example.com").isSmtpConfigured(), "配置探测仍可用于启动 WARN");
    }

    /**
     * 门⑦major 补强（原注释宣称「webhook payload 字段集由本测试锁定」但无此用例）：
     * 本地起一次性 HTTP 端点收 POST，断言 webhook payload 携带全部结构化字段
     * 且对端 500 时如实返回 ok=false（sendAsync 恒 ok=true 的回归同时被锁定）。
     */
    @Test
    void webhookPayloadCarriesStructuredFieldsAndReportsRealOutcome() throws Exception {
        var objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        final String[] body = {null};
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/hook", exchange -> {
                body[0] = new String(exchange.getRequestBody().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
                byte[] out = "{\"err\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(500, out.length);
                exchange.getResponseBody().write(out);
                exchange.close();
            });
            server.start();
            int port = server.getAddress().getPort();

            AlertChannel c = new AlertChannel();
            c.setId(77L);
            c.setTenantId(1L);
            c.setSecret("sec");
            var sender = new WebhookChannelSender(java.net.http.HttpClient.newHttpClient(), objectMapper);

            Map<String, Object> fields = new java.util.HashMap<>();
            fields.put("type", "alert.fired");
            fields.put("siteId", 5L);
            fields.put("recordId", 9L);
            fields.put("ruleId", 3L);
            fields.put("level", "urgent");
            fields.put("metric", "soc");
            fields.put("value", 11);
            fields.put("message", "低电量");

            Map<String, Object> r = sender.send(c,
                    URI.create("http://127.0.0.1:" + port + "/hook"), "文本", fields);
            assertFalse(Boolean.TRUE.equals(r.get("ok")), "对端 500 必须如实返回失败（门④R2major）");
            assertEquals(500, r.get("status"));

            var payload = objectMapper.readTree(body[0]);
            assertEquals("alert.fired", payload.get("type").asText());
            assertEquals(5, payload.get("siteId").asInt());
            assertEquals(9, payload.get("recordId").asInt());
            assertEquals(3, payload.get("ruleId").asInt());
            assertEquals("urgent", payload.get("level").asText());
            assertEquals("soc", payload.get("metric").asText());
            assertEquals(11, payload.get("value").asInt());
            assertEquals("低电量", payload.get("message").asText());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void emailChannelMessageDistinguishesUnwiredFromFailed() {
        var objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var sender = new EmailChannelSender(new LoggingEmailSender(""), objectMapper);
        AlertChannel c = new AlertChannel();
        c.setConfig("{\"recipients\":[\"a@example.com\"]}");
        Map<String, Object> r = sender.send(c, null, "text", null);
        assertFalse((Boolean) r.get("ok"));
        assertTrue(((String) r.get("message")).contains("未接线"), "提示应明示未接线: " + r.get("message"));
    }
}
