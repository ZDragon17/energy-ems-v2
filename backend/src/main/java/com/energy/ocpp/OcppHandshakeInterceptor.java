package com.energy.ocpp;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.iot.auth.DeviceApiKey;
import com.energy.iot.auth.DeviceApiKeyService;
import com.energy.ocpp.config.OcppProperties;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * OCPP WebSocket 握手拦截器：子协议协商校验 + 设备 Key 鉴权 + 租户上下文恢复。
 *
 * <p>明文 Key 只在本类栈帧内短暂存在：取自 {@code Sec-WebSocket-Protocol} 的
 * {@code ak_} 项，交给 {@link DeviceApiKeyService#verify(String)}，日志只打印
 * {@link OcppLogSanitizer#maskKey(String)}；attributes 只放 {@link OcppContext}。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OcppHandshakeInterceptor implements HandshakeInterceptor {

    private static final String PATH_PATTERN = "/ocpp/{chargePointId}";
    private static final String KEY_PREFIX = "ak_";
    /** Spring 7 的 HttpHeaders 不再暴露该常量，直接用规范头名。 */
    private static final String SEC_WEBSOCKET_PROTOCOL = "Sec-WebSocket-Protocol";
    private static final String REASON_INVALID_KEY = "invalid-api-key";
    private static final String REASON_MISSING_SUBPROTOCOL = "missing-subprotocol";
    private static final String REASON_INVALID_CP_ID = "invalid-charge-point-id";
    private static final String REASON_INTERNAL = "internal-error";

    private final DeviceApiKeyService deviceApiKeyService;
    private final OcppDeviceBindingService bindingService;
    private final OcppProperties properties;

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes)
            throws Exception {
        // WebSocket 握手线程会被容器复用：进入时先清，避免上一次请求的租户残留
        TenantContext.clear();
        String cpId = "";
        String plainKey = null;
        try {
            cpId = extractChargePointId(request.getURI().getPath());
            if (cpId == null) {
                reject(response, 400, REASON_INVALID_CP_ID);
                return false;
            }
            // 复审 3.3：cpId 是业务查询键（resolveForHandshake 查库），不得经 cpId() 脱敏改写；
            // 日志展示处才统一用 OcppLogSanitizer.cpId(cpId)。extractChargePointId 已正则白名单校验。

            List<String> protocols = extractProtocols(request);
            if (!protocols.contains(properties.getSubprotocol())) {
                reject(response, 400, REASON_MISSING_SUBPROTOCOL);
                return false;
            }
            List<String> keys = protocols.stream().filter(p -> p.startsWith(KEY_PREFIX)).toList();
            if (keys.size() > 1) {
                // 多密钥视为配置错误/重放尝试，fail-closed
                reject(response, 401, REASON_INVALID_KEY);
                return false;
            }
            if (keys.size() == 1) {
                plainKey = keys.get(0);
            } else {
                // 可选兼容：Authorization: Bearer ak_xxx（子协议 key 优先）
                String auth = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
                if (auth != null && auth.startsWith("Bearer ")) {
                    plainKey = auth.substring("Bearer ".length()).trim();
                }
            }
            if (plainKey == null || !plainKey.startsWith(KEY_PREFIX)) {
                reject(response, 401, REASON_INVALID_KEY);
                return false;
            }

            DeviceApiKey apiKey = deviceApiKeyService.verify(plainKey);
            if (apiKey == null) {
                log.warn("event=ocpp.handshake.rejected cp={} key={} reason={}",
                        OcppLogSanitizer.cpId(cpId), OcppLogSanitizer.maskKey(plainKey), REASON_INVALID_KEY);
                reject(response, 401, REASON_INVALID_KEY);
                return false;
            }

            OcppContext context = bindingService.resolveForHandshake(cpId, apiKey);
            // attributes 只放 OcppContext，禁止放明文 key 或请求头
            attributes.put(OcppContext.SESSION_ATTRIBUTE, context);
            log.info("event=ocpp.handshake.ok cp={} key={} device={}",
                    OcppLogSanitizer.cpId(cpId), OcppLogSanitizer.maskKey(plainKey), context.deviceId());
            return true;
        } catch (BusinessException e) {
            String reason = OcppLogSanitizer.excerpt(e.getMessage(), 64);
            log.warn("event=ocpp.handshake.rejected cp={} key={} reason={}",
                    OcppLogSanitizer.cpId(cpId), OcppLogSanitizer.maskKey(plainKey), reason);
            reject(response, 403, reason);
            return false;
        } catch (Exception e) {
            // 不打印异常 message（可能含请求头原文），只记类型
            log.warn("event=ocpp.handshake.error cp={} cause={}",
                    OcppLogSanitizer.cpId(cpId), e.getClass().getSimpleName());
            reject(response, 500, REASON_INTERNAL);
            return false;
        } finally {
            TenantContext.clear();
        }
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        TenantContext.clear();
    }

    /**
     * 解析 URL 模板变量，不依赖 Spring WebSocket 版本差异。
     *
     * @param path 请求路径
     * @return 桩编号；格式非法返回 null
     */
    private String extractChargePointId(String path) {
        if (path == null) {
            return null;
        }
        String cpId = new AntPathMatcher().extractUriTemplateVariables(PATH_PATTERN, path).get("chargePointId");
        if (cpId == null || cpId.isBlank() || cpId.length() > 64
                || !cpId.matches("[A-Za-z0-9_.\\-]+")) {
            return null;
        }
        return cpId;
    }

    /**
     * 展平子协议头（容器可能给一个逗号分隔项，也可能给多个项）。
     *
     * @param request 握手请求
     * @return 已 trim 的非空 token 列表
     */
    private List<String> extractProtocols(ServerHttpRequest request) {
        List<String> tokens = new ArrayList<>();
        List<String> headerValues = request.getHeaders().get(SEC_WEBSOCKET_PROTOCOL);
        if (headerValues == null) {
            return tokens;
        }
        for (String value : headerValues) {
            if (value == null) {
                continue;
            }
            for (String part : value.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    tokens.add(trimmed);
                }
            }
        }
        return tokens;
    }

    /**
     * 拒绝握手并尽量保证真实 HTTP 状态码。
     *
     * <p>Spring 握手拦截器返回 false 时，容器（Tomcat）可能把状态码强制改成 400；
     * 通过原生响应 {@code sendError} 兜底，保证 401/403/400 对桩侧真实可见。</p>
     *
     * @param response 握手响应
     * @param status   HTTP 状态码
     * @param reason   固定原因码（不含密钥）
     * @throws IOException 原生响应提交失败
     */
    private void reject(ServerHttpResponse response, int status, String reason) throws IOException {
        HttpStatus httpStatus = HttpStatus.valueOf(status);
        response.setStatusCode(httpStatus);
        response.getHeaders().set("X-Ocpp-Reason", reason);
        if (status == 401) {
            response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        if (response instanceof ServletServerHttpResponse servletResponse) {
            HttpServletResponse raw = servletResponse.getServletResponse();
            raw.setStatus(status);
            raw.setHeader("X-Ocpp-Reason", reason);
            if (status == 401) {
                raw.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            }
            raw.sendError(status, reason);
        }
    }
}
