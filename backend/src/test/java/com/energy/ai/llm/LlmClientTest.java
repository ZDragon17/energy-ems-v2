package com.energy.ai.llm;

import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LLM 客户端测试：OpenAI 兼容响应解析、未启用语义（409 配置预检）、网关异常降级 503（依赖故障）。
 * 覆写 doSend 注入预置响应，不发起真实网络。
 */
class LlmClientTest {

    /** 预置响应/异常的客户端桩 */
    private static final class StubClient extends LlmClient {
        final int status;
        final String body;
        final Exception failWith;

        StubClient(String baseUrl, int status, String body, Exception failWith) {
            super(new ObjectMapper(), null, baseUrl, "test-model", "", Duration.ofSeconds(5));
            this.status = status;
            this.body = body;
            this.failWith = failWith;
        }

        @Override
        HttpResponse<String> doSend(HttpRequest request) throws Exception {
            if (failWith != null) {
                throw failWith;
            }
            return new HttpResponse<>() {
                @Override public int statusCode() { return status; }
                @Override public HttpRequest request() { return request; }
                @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
                @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
                @Override public String body() { return body; }
                @Override public Optional<javax.net.ssl.SSLSession> sslSession() { return Optional.empty(); }
                @Override public URI uri() { return request.uri(); }
                @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
            };
        }
    }

    @Test
    @DisplayName("正常响应：取 choices[0].message.content")
    void should_parseContent_when_ok() {
        StubClient c = new StubClient("http://gw.local/v1", 200,
                "{\"choices\":[{\"message\":{\"content\":\"诊断结论\"}}]}", null);
        assertEquals("诊断结论", c.chat("system", "facts"));
    }

    @Test
    @DisplayName("base-url 为空：enabled=false，chat 抛 409（配置预检，避开 GEH 500 屏蔽）")
    void should_reportDisabled_when_baseUrlBlank() {
        StubClient c = new StubClient("", 200, "{}", null);
        assertFalse(c.enabled());
        BusinessException e = assertThrows(BusinessException.class, () -> c.chat("s", "u"));
        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("未启用"));
    }

    @Test
    @DisplayName("网关非 2xx：降级 503，不透传网关内部错误体")
    void should_503_when_gatewayError() {
        StubClient c = new StubClient("http://gw.local/v1", 500, "{\"error\":\"boom\"}", null);
        BusinessException e = assertThrows(BusinessException.class, () -> c.chat("s", "u"));
        assertEquals(503, e.getCode());
    }

    @Test
    @DisplayName("网关不可达（IOException）：降级 503")
    void should_503_when_unreachable() {
        StubClient c = new StubClient("http://gw.local/v1", 0, null,
                new IOException("connect refused"));
        BusinessException e = assertThrows(BusinessException.class, () -> c.chat("s", "u"));
        assertEquals(503, e.getCode());
    }

    @Test
    @DisplayName("返回体缺 content：视为空响应报 503")
    void should_503_when_emptyContent() {
        StubClient c = new StubClient("http://gw.local/v1", 200, "{\"choices\":[]}", null);
        assertThrows(BusinessException.class, () -> c.chat("s", "u"));
    }
}
