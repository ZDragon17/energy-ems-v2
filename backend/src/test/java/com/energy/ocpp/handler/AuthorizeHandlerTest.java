package com.energy.ocpp.handler;

import com.energy.ocpp.OcppContext;
import com.energy.ocpp.config.OcppProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 复审 M-12：Authorize 生产 fail-closed 白名单回归（纯 POJO UT，setter 注入 OcppProperties）。
 *
 * <p>按方案 B 结论：{@code @SpringBootTest(properties=...)} 无法影响 {@code new OcppProperties()}，
 * 故用纯 UT + setter 精确注入被测配置，不新增全局 yml、不启动 Spring。
 * 撤销「默认 false / 白名单判定 / accept-all 显式放行」任一段修复即对应断言失败。</p>
 */
class AuthorizeHandlerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OcppProperties properties;
    private AuthorizeHandler handler;
    private OcppContext ctx;

    @BeforeEach
    void setUp() {
        properties = new OcppProperties();   // 默认 authorizeAcceptAll=false、acceptedIdTokens 空
        handler = new AuthorizeHandler(properties, MAPPER);
        ctx = new OcppContext("CP-M12", 1L, 1L, Set.of(1L), "SN-M12", null);
    }

    /** OCPP 2.0.1 AuthorizeRequest.idToken 为 IdTokenType 对象，token 字符串在其 "idToken" 子字段。 */
    private JsonNode authorize(String token) throws Exception {
        return handler.handle(ctx, MAPPER.readTree(
                "{\"idToken\":{\"idToken\":\"" + token + "\",\"type\":\"Central\"}}"));
    }

    private String status(String token) throws Exception {
        return authorize(token).path("idTokenInfo").path("status").asText();
    }

    @Test
    @DisplayName("默认（accept-all=false）且白名单为空 → Invalid（fail-closed）")
    void defaultRejectsWhenWhitelistEmpty() throws Exception {
        assertFalse(properties.isAuthorizeAcceptAll(), "生产默认必须 fail-closed（撤销默认 false 即失败）");
        assertEquals("Invalid", status("ANY-TOKEN"));
    }

    @Test
    @DisplayName("白名单命中 → Accepted；未命中 → Invalid")
    void whitelistMatchAcceptedOthersRejected() throws Exception {
        properties.setAcceptedIdTokens(List.of("TAG-OK", "TAG-2"));
        assertEquals("Accepted", status("TAG-OK"));
        assertEquals("Accepted", status("TAG-2"));
        assertEquals("Invalid", status("TAG-UNKNOWN"), "白名单外 IdToken 一律 Invalid");
    }

    @Test
    @DisplayName("显式 accept-all=true → 仍 Accepted（联调开关不被白名单逻辑吞掉）")
    void explicitAcceptAllStillAccepted() throws Exception {
        properties.setAuthorizeAcceptAll(true);
        assertEquals("Accepted", status("ANY-TOKEN"));
        assertEquals("Accepted", status("TAG-UNKNOWN"), "accept-all=true 时白名单为空/未命中也放行");
    }

    @Test
    @DisplayName("缺少 idToken → Invalid（白名单不命中、不抛异常）")
    void missingIdTokenRejected() throws Exception {
        properties.setAcceptedIdTokens(List.of("TAG-OK"));
        JsonNode response = handler.handle(ctx, MAPPER.readTree("{}"));
        assertEquals("Invalid", response.path("idTokenInfo").path("status").asText());
    }
}
