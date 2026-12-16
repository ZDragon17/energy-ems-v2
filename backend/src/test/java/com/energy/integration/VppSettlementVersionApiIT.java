package com.energy.integration;

import com.energy.vpp.entity.VppSettlement;
import com.energy.vpp.service.VppSettlementService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * VPP 版本/更正/解约 REST 契约（G2-C）：端点、角色、Result 信封业务码。
 *
 * <p>admin（SUPER_ADMIN + 租户 1 已开通 vpp 模块）登录后走真实 HTTP。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class VppSettlementVersionApiIT extends AbstractIT {

    private static final long SITE_A = 9891L;
    private static final long SIGNING_ID = 9915L;
    private static final long ID_MIN = 9915L;
    private static final long ID_MAX = 9919L;

    @Autowired
    private VppSettlementService settlementService;

    @BeforeEach
    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM gl_entry WHERE site_id = ? AND (source_type = 'ems_vpp_settlement' OR reversal_of IN"
                + " (SELECT id FROM gl_entry WHERE site_id = ? AND source_type = 'ems_vpp_settlement'))", SITE_A, SITE_A);
        jdbcTemplate.update("DELETE FROM vpp_settlement WHERE signing_id BETWEEN ? AND ?", ID_MIN, ID_MAX);
        jdbcTemplate.update("DELETE FROM vpp_dispatch WHERE signing_id BETWEEN ? AND ?", ID_MIN, ID_MAX);
        jdbcTemplate.update("DELETE FROM vpp_signing WHERE id BETWEEN ? AND ?", ID_MIN, ID_MAX);
    }

    @Test
    @DisplayName("解约/更正预览/更正提交/历史版本 REST 契约")
    void restEndpointsFollowApprovedContract() {
        jdbcTemplate.update("INSERT INTO vpp_signing (id, tenant_id, site_id, adjustable_kw, "
                        + "capacity_price_per_kw, energy_price_per_kwh, start_date, end_date, status) "
                        + "VALUES (?, 1, ?, 500, 15, 0.5, DATE '2026-01-01', DATE '2026-12-31', 'signed')",
                SIGNING_ID, SITE_A);
        VppSettlement v1 = settlementService.settle(SIGNING_ID, "2026-08");

        String token = login("admin", "admin123");

        // 预览：只读，返回指纹与差额
        Map<String, Object> previewBody = Map.of(
                "reason", "补录凭据",
                "additions", List.of(Map.of(
                        "dispatchDate", "2026-08-05", "reductionKw", 100, "hours", 1)),
                "voidDispatchIds", List.of());
        Map<String, Object> previewResp = post(
                "/api/vpp/settlements/" + v1.getId() + "/corrections/preview", previewBody, token);
        assertEquals(0, code(previewResp));
        Map<String, Object> previewData = data(previewResp);
        assertEquals(50.0, ((Number) previewData.get("delta")).doubleValue(), 0.0001);
        assertEquals(1, ((Number) previewData.get("originalVersion")).intValue());
        String fingerprint = (String) previewData.get("inputFingerprint");
        assertNotNull(fingerprint);
        assertEquals(64, fingerprint.length());

        // 提交：新 current 版本
        Map<String, Object> submitBody = new LinkedHashMap<>();
        submitBody.put("reason", "补录凭据");
        submitBody.put("additions", previewBody.get("additions"));
        submitBody.put("voidDispatchIds", List.of());
        submitBody.put("requestId", UUID.randomUUID().toString());
        submitBody.put("expectedVersion", 1);
        submitBody.put("inputFingerprint", fingerprint);
        Map<String, Object> submitResp = post(
                "/api/vpp/settlements/" + v1.getId() + "/corrections", submitBody, token);
        assertEquals(0, code(submitResp));
        Map<String, Object> submitData = data(submitResp);
        assertEquals(2, ((Number) submitData.get("billVersion")).intValue());
        assertEquals(v1.getId(), ((Number) submitData.get("reversedOf")).longValue());
        assertEquals(0, code(post("/api/vpp/settlements/" + v1.getId() + "/corrections", submitBody, token)));
        assertEquals(2, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM gl_entry r JOIN gl_entry p ON r.reversal_of = p.id
                WHERE p.site_id = ? AND p.source_type = 'ems_vpp_settlement' AND p.source_id = ?
                  AND p.status = 'reversed' AND r.amount = 7500
                """, Integer.class, SITE_A, v1.getId().toString()));
        assertEquals(2, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM gl_entry WHERE site_id = ? AND source_type = 'ems_vpp_settlement'
                  AND source_id = ? AND amount = 7550
                """, Integer.class, SITE_A, submitData.get("id").toString()));

        // 版本列表（全部历史）与默认列表（仅 current）
        Map<String, Object> versionsResp = get(
                "/api/vpp/settlements/" + v1.getId() + "/versions", token);
        assertEquals(0, code(versionsResp));
        assertEquals(2, ((List<?>) versionsResp.get("data")).size());

        Map<String, Object> listResp = get("/api/vpp/settlements?signingId=" + SIGNING_ID, token);
        assertEquals(0, code(listResp));
        assertEquals(1, ((List<?>) listResp.get("data")).size());

        // 解约端点：生效日期落库
        Map<String, Object> terminateResp = post(
                "/api/vpp/signings/" + SIGNING_ID + "/terminate",
                Map.of("effectiveDate", "2026-09-30", "reason", "REST 测试"), token);
        assertEquals(0, code(terminateResp));
        Map<String, Object> terminated = data(terminateResp);
        assertEquals("terminated", terminated.get("status"));
        assertEquals("2026-09-30", terminated.get("terminationEffectiveDate"));

        // 旧 PUT 置 terminated 无生效日 → 业务码 409
        HttpHeaders headers = jsonHeaders(token);
        ResponseEntity<Map> putResp = restTemplate.exchange("/api/vpp/signings/" + SIGNING_ID,
                HttpMethod.PUT,
                new HttpEntity<>(Map.of("siteId", SITE_A, "adjustableKw", 500, "startDate", "2026-01-01",
                        "endDate", "2026-12-31", "status", "terminated"),
                        headers),
                Map.class);
        assertEquals(409, code(putResp.getBody()));
    }

    // ---------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------

    private String login(String username, String password) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange("/api/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("username", username, "password", password), headers), Map.class);
        Map<String, Object> body = data(resp.getBody());
        return String.valueOf(body.get("token"));
    }

    private Map<String, Object> post(String path, Object body, String token) {
        ResponseEntity<Map> resp = restTemplate.exchange(path, HttpMethod.POST,
                new HttpEntity<>(body, jsonHeaders(token)), Map.class);
        return resp.getBody();
    }

    private Map<String, Object> get(String path, String token) {
        ResponseEntity<Map> resp = restTemplate.exchange(path, HttpMethod.GET,
                new HttpEntity<Void>(jsonHeaders(token)), Map.class);
        return resp.getBody();
    }

    private HttpHeaders jsonHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        return headers;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(Map<String, Object> body) {
        return (Map<String, Object>) body.get("data");
    }

    private static int code(Map<String, Object> body) {
        return body == null ? -1 : ((Number) body.get("code")).intValue();
    }
}
