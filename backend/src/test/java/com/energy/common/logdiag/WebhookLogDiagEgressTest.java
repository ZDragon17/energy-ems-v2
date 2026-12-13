package com.energy.common.logdiag;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.energy.common.exception.BusinessException;
import com.energy.common.observability.logdiag.LogDiagProperties;
import com.energy.common.observability.logdiag.WebhookLogDiagEgress;
import com.energy.common.security.OutboundUrlGuard;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** 只访问本机 fake HttpServer；不使用部署 URL 或真实通知密钥。 */
class WebhookLogDiagEgressTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) server.stop(0);
    }

    @Test
    void markdownUsesWecomPayloadAndErrcodeZeroSucceeds() throws Exception {
        AtomicReference<JsonNode> payload = new AtomicReference<>();
        AtomicReference<String> headerSecret = new AtomicReference<>();
        start(exchange -> {
            payload.set(readJson(exchange));
            headerSecret.set(exchange.getRequestHeaders().getFirst("X-Webhook-Secret"));
            reply(exchange, 200, "{\"errcode\":0,\"errmsg\":\"ok\"}");
        });

        Map<String, Object> receipt = egress("markdown", "fake-header-key").send("巡检", "已知事件=2");

        assertThat(receipt).containsEntry("ok", true).containsEntry("status", 200);
        assertThat(payload.get().size()).isEqualTo(2);
        assertThat(payload.get().path("msgtype").asText()).isEqualTo("markdown");
        assertThat(payload.get().path("markdown").size()).isEqualTo(1);
        assertThat(payload.get().path("markdown").path("content").asText()).isEqualTo("## 巡检\n\n已知事件=2");
        assertThat(headerSecret.get()).isEqualTo("fake-header-key");
    }

    @ParameterizedTest
    @ValueSource(strings = {"45009", "-1", "null", "\"denied\"", "0.5", "false"})
    void http200WithFailedOrInvalidErrcodeIsNotSuccess(String code) throws Exception {
        String sensitive = "fake-url-key-and-remote-sensitive-message";
        start(exchange -> reply(exchange, 200, "{\"errcode\":" + code + ",\"errmsg\":\"" + sensitive + "\"}"));

        Map<String, Object> receipt = egress("markdown", "").send("巡检", "事件=2");

        assertThat(receipt).containsEntry("ok", false).containsEntry("status", 200);
        assertThat(receipt.get("message")).isEqualTo("webhook 返回失败 errcode");
        assertThat(receipt.toString()).doesNotContain(sensitive, url());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "accepted", "{\"accepted\":true}", "{}"})
    void genericWebhookWithoutErrcodeUses2xx(String body) throws Exception {
        start(exchange -> reply(exchange, body.isEmpty() ? 204 : 202, body));

        assertThat(egress("text", "").send("巡检", "事件=2")).containsEntry("ok", true);
    }

    @Test
    void malformedJsonReceiptFailsWithoutEchoingBody() throws Exception {
        start(exchange -> reply(exchange, 200, "{\"errcode\":45009,\"errmsg\":\"fake-sensitive"));

        Map<String, Object> receipt = egress("markdown", "").send("巡检", "事件=2");

        assertThat(receipt).containsEntry("ok", false);
        assertThat(receipt.toString()).doesNotContain("fake-sensitive");
    }

    @Test
    void non2xxDoesNotEchoRemoteErrorBody() throws Exception {
        start(exchange -> reply(exchange, 500, "fake-sensitive-error-body"));

        Map<String, Object> receipt = egress("text", "").send("巡检", "事件=2");

        assertThat(receipt).containsEntry("ok", false).containsEntry("status", 500)
                .containsEntry("message", "webhook 返回非 2xx");
        assertThat(receipt.toString()).doesNotContain("fake-sensitive-error-body", url());
    }

    @ParameterizedTest
    @ValueSource(strings = {"markdown", "text"})
    void contentLimitIncludesTitleAndDoesNotSplitUtf8OrHeaderSecret(String format) throws Exception {
        AtomicReference<JsonNode> payload = new AtomicReference<>();
        AtomicReference<String> headerSecret = new AtomicReference<>();
        start(exchange -> {
            payload.set(readJson(exchange));
            headerSecret.set(exchange.getRequestHeaders().getFirst("X-Webhook-Secret"));
            reply(exchange, 200, "{\"errcode\":0}");
        });
        String title = "巡检🙂".repeat(10);
        String secret = "fake-header-key-" + "abcdef".repeat(60);

        assertThat(egress(format, secret).send(title, "告警🙂".repeat(1500))).containsEntry("ok", true);

        JsonNode actual = payload.get();
        assertThat(actual.size()).isEqualTo(2);
        assertThat(actual.path("msgtype").asText()).isEqualTo(format);
        String content = actual.path(format).path("content").asText();
        assertThat(content).startsWith(("markdown".equals(format) ? "## " : "") + title + "\n\n")
                .endsWith("[摘要已截断]").doesNotContain("�");
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        assertThat(bytes.length).isLessThanOrEqualTo("markdown".equals(format) ? 4096 : 2048);
        assertThat(new String(bytes, StandardCharsets.UTF_8)).isEqualTo(content);
        assertThat(headerSecret.get()).isEqualTo(secret);
    }

    @Test
    void truncationDoesNotLeaveHalfSecretPlaceholder() throws Exception {
        AtomicReference<String> content = new AtomicReference<>();
        start(exchange -> {
            content.set(readJson(exchange).path("markdown").path("content").asText());
            reply(exchange, 200, "{\"errcode\":0}");
        });
        int budget = 4096 - "\n\n[摘要已截断]".getBytes(StandardCharsets.UTF_8).length;
        String heading = "## test\n\n";
        String summary = "a".repeat(budget - heading.length() - 5) + "{{SECRET_" + "fake_marker}}" + "b".repeat(100);

        egress("markdown", "").send("test", summary);

        assertThat(content.get()).doesNotContain("{{", "fake_marker").endsWith("[摘要已截断]");
    }

    @Test
    void responseAtLimitIsAcceptedButOneMoreByteIsRejected() throws Exception {
        AtomicInteger responseSize = new AtomicInteger(8192);
        start(exchange -> reply(exchange, 200, "a".repeat(responseSize.get())));
        WebhookLogDiagEgress egress = egress("markdown", "");

        assertThat(egress.send("巡检", "事件=2")).containsEntry("ok", true);
        responseSize.set(8193);
        assertThatThrownBy(() -> egress.send("巡检", "事件=2"))
                .isInstanceOf(BusinessException.class).hasMessage("日志诊断 webhook 发送失败");
    }

    @Test
    void openResponseBodyStillHasFiveSecondOverallDeadline() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        start(exchange -> {
            try {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        try {
            assertTimeout(Duration.ofSeconds(9), () ->
                    assertThatThrownBy(() -> egress("markdown", "").send("巡检", "事件=2"))
                            .isInstanceOf(BusinessException.class).hasMessage("日志诊断 webhook 发送失败"));
        } finally {
            release.countDown();
        }
    }

    @Test
    void redirectIsNotFollowed() throws Exception {
        AtomicInteger redirected = new AtomicInteger();
        start(exchange -> {
            exchange.getResponseHeaders().add("Location", "/redirected");
            reply(exchange, 302, "");
        });
        server.createContext("/redirected", exchange -> {
            redirected.incrementAndGet();
            reply(exchange, 200, "{\"errcode\":0}");
        });

        assertThat(egress("markdown", "").send("巡检", "事件=2"))
                .containsEntry("ok", false).containsEntry("status", 302);
        assertThat(redirected.get()).isZero();
    }

    @Test
    void privateTargetIsRejectedBeforeSending() throws Exception {
        AtomicInteger received = new AtomicInteger();
        start(exchange -> {
            received.incrementAndGet();
            reply(exchange, 200, "{\"errcode\":0}");
        });
        String sensitiveUrl = url() + "?key=fake-url-key";
        WebhookLogDiagEgress egress = new WebhookLogDiagEgress(properties(), new OutboundUrlGuard(false), mapper,
                sensitiveUrl, "fake-header-key", "markdown");

        assertThatThrownBy(() -> egress.send("巡检", "事件=2"))
                .isInstanceOf(BusinessException.class).hasMessage("日志诊断 webhook 目标地址不允许");
        assertThat(received.get()).isZero();
    }

    @Test
    void targetGuardIsInvokedForEverySend() throws Exception {
        start(exchange -> reply(exchange, 200, "{\"errcode\":0}"));
        OutboundUrlGuard guard = spy(new OutboundUrlGuard(true));
        WebhookLogDiagEgress egress = new WebhookLogDiagEgress(properties(), guard, mapper, url(), "", "markdown");

        egress.send("巡检", "事件=2");
        egress.send("巡检", "事件=2");

        verify(guard, times(2)).assertAllowed(url());
    }

    @Test
    void clientFailureDoesNotLogOrReturnUrlSecretOrThrowable() throws Exception {
        AtomicInteger received = new AtomicInteger();
        start(exchange -> {
            received.incrementAndGet();
            reply(exchange, 200, "{}");
        });
        String sensitiveUrl = url() + "?key=fake-url-key";
        String badSecret = "fake-header-secret\ninvalid";
        WebhookLogDiagEgress egress = new WebhookLogDiagEgress(properties(), new OutboundUrlGuard(true), mapper,
                sensitiveUrl, badSecret, "markdown");
        Logger logger = (Logger) LoggerFactory.getLogger(WebhookLogDiagEgress.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThatThrownBy(() -> egress.send("巡检", "事件=2"))
                    .isInstanceOf(BusinessException.class).hasMessage("日志诊断 webhook 发送失败");
            assertThat(appender.list).isNotEmpty();
            for (ILoggingEvent event : appender.list) {
                assertThat(event.getFormattedMessage()).doesNotContain(sensitiveUrl, "fake-url-key", "fake-header-secret");
                assertThat(event.getThrowableProxy()).isNull();
            }
            assertThat(received.get()).isZero();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private void start(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webhook", handler);
        server.start();
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/webhook";
    }

    private WebhookLogDiagEgress egress(String format, String secret) {
        return new WebhookLogDiagEgress(properties(), new OutboundUrlGuard(true), mapper, url(), secret, format);
    }

    private static LogDiagProperties properties() {
        LogDiagProperties props = new LogDiagProperties();
        props.setEgressEnabled(true);
        return props;
    }

    /** 先读完请求体再解析：Jackson 解析 InputStream 会把它关闭，之后 reply() 就无法再消费请求体。 */
    private JsonNode readJson(HttpExchange exchange) throws IOException {
        return mapper.readTree(exchange.getRequestBody().readAllBytes());
    }

    private static void reply(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
        }
    }
}
