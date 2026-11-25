package com.energy.ocpp;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.iot.auth.DeviceApiKey;
import com.energy.iot.auth.DeviceApiKeyService;
import com.energy.ocpp.config.OcppProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.socket.WebSocketHandler;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 握手鉴权集成测试（T01/T02 验收点）：子协议协商、401/403/400 状态码、
 * 跨租户拒绝、TenantContext 清理、明文 Key 不进日志。
 *
 * <p>用 Spring 的 MockHttpServletRequest/Response 驱动真实
 * {@link OcppHandshakeInterceptor#beforeHandshake}，覆盖状态码与响应头逻辑。
 * 与 Tomcat 实际握手的差异见文末说明：容器可能在返回 false 时改写状态码，
 * 拦截器已用 {@code ServletServerHttpResponse.sendError} 兜底，此处断言的是
 * 原生 ServletResponse 上最终可见的状态码/原因码。</p>
 */
class OcppHandshakeIT {

    private static final Long TENANT = 1L;
    private static final Long DEVICE = 7L;
    private static final Long SITE = 3L;
    private static final String CP = "CP-IT-001";
    private static final String SN = "SN-IT-001";
    private static final String PLAIN_KEY = "ak_Abcdefghijklmnopqrstuvwxyz123456";
    private static final String MASKED_KEY = "ak_****3456";

    private DeviceApiKeyService deviceApiKeyService;
    private OcppDeviceBindingService bindingService;
    private OcppHandshakeInterceptor interceptor;
    private MockHttpServletResponse rawResponse;
    private ServerHttpResponse response;
    private WebSocketHandler wsHandler;
    private Map<String, Object> attributes;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        deviceApiKeyService = mock(DeviceApiKeyService.class);
        bindingService = mock(OcppDeviceBindingService.class);
        interceptor = new OcppHandshakeInterceptor(deviceApiKeyService, bindingService, new OcppProperties());
        rawResponse = new MockHttpServletResponse();
        response = new ServletServerHttpResponse(rawResponse);
        wsHandler = mock(WebSocketHandler.class);
        attributes = new HashMap<>();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private ServerHttpRequest request(String path, String protocols, String authorization) {
        MockHttpServletRequest servlet = new MockHttpServletRequest("GET", path);
        if (protocols != null) {
            servlet.addHeader("Sec-WebSocket-Protocol", protocols);
        }
        if (authorization != null) {
            servlet.addHeader(HttpHeaders.AUTHORIZATION, authorization);
        }
        return new ServletServerHttpRequest(servlet);
    }

    private DeviceApiKey key(Long tenantId) {
        DeviceApiKey key = new DeviceApiKey();
        key.setId(11L);
        key.setTenantId(tenantId);
        key.setDeviceId(DEVICE);
        key.setStatus("active");
        key.setKeySuffix("3456");
        return key;
    }

    private OcppContext boundContext() {
        return new OcppContext(CP, DEVICE, TENANT, Set.of(SITE), SN, null);
    }

    // ---------------- 成功路径 ----------------

    @Test
    @DisplayName("有效 Key + 已绑定 cpId + ocpp2.0.1 子协议 → 握手通过，attributes 只放 OcppContext")
    void validHandshakePassesWithSafeAttributes() throws Exception {
        DeviceApiKey apiKey = key(TENANT);
        when(deviceApiKeyService.verify(PLAIN_KEY)).thenReturn(apiKey);
        OcppContext context = boundContext();
        when(bindingService.resolveForHandshake(CP, apiKey)).thenReturn(context);

        boolean ok = interceptor.beforeHandshake(
                request("/ocpp/" + CP, "ocpp2.0.1, " + PLAIN_KEY, null),
                response, wsHandler, attributes);

        assertTrue(ok);
        assertSame(context, attributes.get(OcppContext.SESSION_ATTRIBUTE));
        assertEquals(1, attributes.size(), "attributes 不得携带明文 Key 或请求头");
        assertFalse(attributes.values().stream().anyMatch(v -> v instanceof String s && s.contains("ak_")));
        assertNull(TenantContext.getTenantId(), "握手线程 finally 必须 clear");
    }

    @Test
    @DisplayName("兼容路径：子协议只给 ocpp2.0.1，Key 从 Authorization: Bearer 读取")
    void bearerHeaderFallback() throws Exception {
        DeviceApiKey apiKey = key(TENANT);
        when(deviceApiKeyService.verify(PLAIN_KEY)).thenReturn(apiKey);
        when(bindingService.resolveForHandshake(CP, apiKey)).thenReturn(boundContext());

        boolean ok = interceptor.beforeHandshake(
                request("/ocpp/" + CP, "ocpp2.0.1", "Bearer " + PLAIN_KEY),
                response, wsHandler, attributes);

        assertTrue(ok);
        verify(deviceApiKeyService).verify(PLAIN_KEY);
    }

    // ---------------- 鉴权失败 ----------------

    @Test
    @DisplayName("无效 Key → 401 + WWW-Authenticate + X-Ocpp-Reason=invalid-api-key")
    void invalidKeyReturns401() throws Exception {
        when(deviceApiKeyService.verify(PLAIN_KEY)).thenReturn(null);

        boolean ok = interceptor.beforeHandshake(
                request("/ocpp/" + CP, "ocpp2.0.1, " + PLAIN_KEY, null),
                response, wsHandler, attributes);

        assertFalse(ok);
        assertEquals(401, rawResponse.getStatus());
        assertEquals("invalid-api-key", rawResponse.getHeader("X-Ocpp-Reason"));
        assertEquals("Bearer", rawResponse.getHeader("WWW-Authenticate"));
        verify(bindingService, never()).resolveForHandshake(anyString(), any());
        assertNull(TenantContext.getTenantId());
    }

    @Test
    @DisplayName("过期/吊销 Key（verify 返回 null）→ 401，不进入绑定校验")
    void expiredKeyReturns401() throws Exception {
        when(deviceApiKeyService.verify(PLAIN_KEY)).thenReturn(null);

        boolean ok = interceptor.beforeHandshake(
                request("/ocpp/" + CP, "ocpp2.0.1, " + PLAIN_KEY, null),
                response, wsHandler, attributes);

        assertFalse(ok);
        assertEquals(401, rawResponse.getStatus());
        assertEquals("invalid-api-key", rawResponse.getHeader("X-Ocpp-Reason"));
        assertTrue(attributes.isEmpty());
    }

    @Test
    @DisplayName("未绑定 cpId → 403 + X-Ocpp-Reason=unbound-charge-point")
    void unboundChargePointReturns403() throws Exception {
        DeviceApiKey apiKey = key(TENANT);
        when(deviceApiKeyService.verify(PLAIN_KEY)).thenReturn(apiKey);
        when(bindingService.resolveForHandshake(eq(CP), any()))
                .thenThrow(new BusinessException(403, OcppDeviceBindingService.REASON_UNBOUND));

        boolean ok = interceptor.beforeHandshake(
                request("/ocpp/" + CP, "ocpp2.0.1, " + PLAIN_KEY, null),
                response, wsHandler, attributes);

        assertFalse(ok);
        assertEquals(403, rawResponse.getStatus());
        assertEquals(OcppDeviceBindingService.REASON_UNBOUND, rawResponse.getHeader("X-Ocpp-Reason"));
        assertNull(TenantContext.getTenantId());
    }

    @Test
    @DisplayName("Key 与绑定设备不匹配 → 403 + device-key-mismatch")
    void deviceKeyMismatchReturns403() throws Exception {
        DeviceApiKey apiKey = key(TENANT);
        when(deviceApiKeyService.verify(PLAIN_KEY)).thenReturn(apiKey);
        when(bindingService.resolveForHandshake(eq(CP), any()))
                .thenThrow(new BusinessException(403, OcppDeviceBindingService.REASON_MISMATCH));

        boolean ok = interceptor.beforeHandshake(
                request("/ocpp/" + CP, "ocpp2.0.1, " + PLAIN_KEY, null),
                response, wsHandler, attributes);

        assertFalse(ok);
        assertEquals(403, rawResponse.getStatus());
        assertEquals(OcppDeviceBindingService.REASON_MISMATCH, rawResponse.getHeader("X-Ocpp-Reason"));
    }

    @Test
    @DisplayName("A 租户 Key 连 B 租户 cpId → 403（租户条件在 resolveForHandshake 内生效）")
    void crossTenantKeyReturns403() throws Exception {
        DeviceApiKey apiKeyFromTenantA = key(2L);
        when(deviceApiKeyService.verify(PLAIN_KEY)).thenReturn(apiKeyFromTenantA);
        when(bindingService.resolveForHandshake(eq(CP), eq(apiKeyFromTenantA)))
                .thenThrow(new BusinessException(403, OcppDeviceBindingService.REASON_MISMATCH));

        boolean ok = interceptor.beforeHandshake(
                request("/ocpp/" + CP, "ocpp2.0.1, " + PLAIN_KEY, null),
                response, wsHandler, attributes);

        assertFalse(ok);
        assertEquals(403, rawResponse.getStatus());
        assertTrue(attributes.isEmpty(), "跨租户拒绝后不得写入任何会话属性");
    }

    // ---------------- 协议/参数失败 ----------------

    @Test
    @DisplayName("缺少 ocpp2.0.1 子协议 → 400 + missing-subprotocol，且不验 Key")
    void missingSubprotocolReturns400() throws Exception {
        boolean ok = interceptor.beforeHandshake(
                request("/ocpp/" + CP, PLAIN_KEY, null),
                response, wsHandler, attributes);

        assertFalse(ok);
        assertEquals(400, rawResponse.getStatus());
        assertEquals("missing-subprotocol", rawResponse.getHeader("X-Ocpp-Reason"));
        verify(deviceApiKeyService, never()).verify(anyString());
    }

    @Test
    @DisplayName("多个 ak_ 子协议项 → 401（fail-closed，防重放/配置错误）")
    void multipleKeysReturn401() throws Exception {
        boolean ok = interceptor.beforeHandshake(
                request("/ocpp/" + CP, "ocpp2.0.1, " + PLAIN_KEY + ", ak_otherkey1234", null),
                response, wsHandler, attributes);

        assertFalse(ok);
        assertEquals(401, rawResponse.getStatus());
        assertEquals("invalid-api-key", rawResponse.getHeader("X-Ocpp-Reason"));
        verify(deviceApiKeyService, never()).verify(anyString());
    }

    @Test
    @DisplayName("chargePointId 超过 64 字符/含非法字符 → 400 + invalid-charge-point-id")
    void invalidChargePointIdReturns400() throws Exception {
        boolean ok = interceptor.beforeHandshake(
                request("/ocpp/" + "A".repeat(65), "ocpp2.0.1, " + PLAIN_KEY, null),
                response, wsHandler, attributes);

        assertFalse(ok);
        assertEquals(400, rawResponse.getStatus());
        assertEquals("invalid-charge-point-id", rawResponse.getHeader("X-Ocpp-Reason"));
    }

    // ---------------- 密钥不泄露 ----------------

    @Test
    @DisplayName("日志/响应绝不出现 ak_ 明文：maskKey 只留后 4 位，sanitize/excerpt 兜底")
    void plainKeyNeverLeaks() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(OcppHandshakeInterceptor.class);
        Level previousLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.WARN);
        when(deviceApiKeyService.verify(PLAIN_KEY)).thenReturn(null);
        try {
            interceptor.beforeHandshake(
                    request("/ocpp/" + CP, "ocpp2.0.1, " + PLAIN_KEY, null),
                    response, wsHandler, attributes);

            assertFalse(appender.list.isEmpty(), "应记录脱敏后的拒绝日志");
            for (ILoggingEvent event : appender.list) {
                assertFalse(event.getFormattedMessage().contains(PLAIN_KEY),
                        "日志不得出现明文 Key: " + event.getFormattedMessage());
                assertFalse(event.getFormattedMessage().contains("Abcdefghij"));
            }
            assertEquals(MASKED_KEY, OcppLogSanitizer.maskKey(PLAIN_KEY));
            assertFalse(OcppLogSanitizer.maskKey(PLAIN_KEY).contains("Abcdefghij"));
            assertFalse(OcppLogSanitizer.sanitize("key=" + PLAIN_KEY).contains(PLAIN_KEY));
            assertTrue(OcppLogSanitizer.excerpt("k=" + PLAIN_KEY, 8).endsWith("..."));
            assertEquals("CP_1_2", OcppLogSanitizer.cpId("CP/1\n2"));
            assertFalse(String.valueOf(attributes).contains(PLAIN_KEY));
            assertFalse(String.valueOf(rawResponse.getHeader("X-Ocpp-Reason")).contains(PLAIN_KEY));
            assertFalse(String.valueOf(rawResponse.getHeader("WWW-Authenticate")).contains(PLAIN_KEY));
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previousLevel);
            appender.stop();
        }
    }

    @Test
    @DisplayName("afterHandshake 无条件清理 TenantContext（双保险）")
    void afterHandshakeClearsTenantContext() {
        TenantContext.setTenantId(99L);

        interceptor.afterHandshake(
                request("/ocpp/" + CP, "ocpp2.0.1", null), response, wsHandler, null);

        assertNull(TenantContext.getTenantId());
    }

    /*
     * 容器差异说明：本测试通过 ServletServerHttpResponse 直接断言原生
     * HttpServletResponse 的状态码（401/403/400）。Spring 握手拦截器返回 false
     * 后，部分容器实现可能改写最终响应码；生产实现已在 reject() 中调用
     * sendError(status, reason) 兜底，真实 101/401/403 仍以 P1 真机联调为准。
     */
}
