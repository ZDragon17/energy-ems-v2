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

import java.util.List;

/**
 * Authorize（🟡 合法应答 + 审计）：默认 fail-closed（复审 M-12）。
 *
 * <p>未开启 accept-all 时只认 accepted-id-tokens 白名单，白名单为空/未配置一律 Invalid；
 * 命中白名单才 Accepted。不声称完成 RFID/IdToken 绑定——该表是待扩展项。业务拒绝走
 * CALLRESULT 的 {@code status=Invalid}（OCPP 2.0.1 IdTokenInfo.status 语义），不是 CALLERROR，
 * 且日志对 IdToken 脱敏（excerpt 8）、绝不打印 ak_ 密钥。</p>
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
        } else {
            // 复审 M-12：未开启 accept-all 时只认白名单；白名单为空/未配置一律 Invalid（fail-closed），
            // 命中白名单才 Accepted，符合 OCPP 2.0.1 语义（业务拒绝走 CALLRESULT，不是 CALLERROR）。
            List<String> whitelist = properties.getAcceptedIdTokens();
            if (whitelist != null && !whitelist.isEmpty() && idToken != null
                    && whitelist.contains(idToken)) {
                status = "Accepted";
            }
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
