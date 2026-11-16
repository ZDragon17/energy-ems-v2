package com.energy.iot.auth;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * EMQX 5 HTTP 认证/授权回调入口（broker 调用，匿名可达）。
 *
 * <p>响应体不走统一 Result 信封：EMQX 只识别顶层 {@code result} 字段
 * （allow / deny / ignore），包一层会被当作无效响应。请求体字段由 broker 侧
 * body 模板决定，模板见 {@code deploy/emqx/emqx-auth.hocon}。</p>
 */
@RestController
@RequestMapping("/api/device-auth/emqx")
@RequiredArgsConstructor
public class EmqxHookController {

    private final EmqxAuthService emqxAuthService;

    /**
     * 连接认证回调。
     *
     * @param body {"username": SN 或平台账号, "password": API-Key 或平台口令}
     * @return {"result": "allow|deny", "is_superuser": bool}
     */
    @com.energy.system.aop.NoAudit("EMQX 每次连接回调，量大且为设备凭证校验")
    @PostMapping("/authn")
    public Map<String, Object> authn(@RequestBody Map<String, String> body) {
        EmqxAuthService.AuthnResult r = emqxAuthService.authenticate(body.get("username"), body.get("password"));
        return Map.of("result", toWire(r.decision()), "is_superuser", r.superuser());
    }

    /**
     * 发布/订阅授权回调。
     *
     * @param body {"username": ..., "topic": ..., "action": "publish|subscribe"}
     * @return {"result": "allow|deny"}
     */
    @com.energy.system.aop.NoAudit("EMQX 每次订阅/发布回调，量大且为设备凭证校验")
    @PostMapping("/authz")
    public Map<String, Object> authz(@RequestBody Map<String, String> body) {
        EmqxAuthService.Decision d = emqxAuthService.authorize(
                body.get("username"), body.get("topic"), body.get("action"));
        return Map.of("result", toWire(d));
    }

    private static String toWire(EmqxAuthService.Decision d) {
        return d == EmqxAuthService.Decision.ALLOW ? "allow" : "deny";
    }
}
