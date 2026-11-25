package com.energy.ocpp.handler;

import com.energy.ocpp.OcppContext;
import com.energy.ocpp.OcppLogSanitizer;
import com.energy.ocpp.OcppRequestHandler;
import com.energy.ocpp.config.OcppProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Authorize（🟡 合法应答 + 审计）：默认 accept-all；关闭后按白名单匹配，未配置则 Invalid。
 *
 * <p>不声称完成 RFID/IdToken 绑定——该表是待扩展项。业务拒绝走 CALLRESULT
 * 的 {@code status=Invalid}，不是 CALLERROR。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuthorizeHandler implements OcppRequestHandler {

    private final OcppProperties properties;
    private final ObjectMapper objectMapper;

    @Override
    public String action() {
        return "Authorize";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        String idToken = OcppRequestHandler.text(payload.path("idToken"), "idToken");
        String status = "Invalid";
        if (properties.isAuthorizeAcceptAll()) {
            status = "Accepted";
        } else if (idToken != null && properties.getAcceptedIdTokens().contains(idToken)) {
            status = "Accepted";
        }
        log.info("event=ocpp.authorize cp={} token={} status={} mode={}",
                OcppLogSanitizer.cpId(ctx.chargePointId()),
                OcppLogSanitizer.excerpt(idToken, 8), status,
                properties.isAuthorizeAcceptAll() ? "accept-all" : "whitelist");
        ObjectNode info = objectMapper.createObjectNode();
        info.put("status", status);
        ObjectNode response = objectMapper.createObjectNode();
        response.set("idTokenInfo", info);
        return response;
    }
}
