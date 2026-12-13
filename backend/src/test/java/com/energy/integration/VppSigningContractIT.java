package com.energy.integration;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.vpp.dto.DispatchRequest;
import com.energy.vpp.dto.SigningRequest;
import com.energy.vpp.entity.VppSigning;
import com.energy.vpp.service.VppDispatchService;
import com.energy.vpp.service.VppSettlementService;
import com.energy.vpp.service.VppSigningService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 第 8 站：独立租户/站点 + 真 PG，验证状态、期间与真实 HTTP 凭据链。
 * 服务层用例覆盖非 HTTP 调用；每例仅清理自己生成的租户数据，不依赖固定 ID 段。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class VppSigningContractIT extends AbstractIT {

    private static final String PASS = "walkthrough-pass";
    private final YearMonth month = YearMonth.now().minusMonths(2);
    private Long tenantId, siteId, roleId, userId;
    private String token;

    @Autowired private VppSigningService signingService;
    @Autowired private VppSettlementService settlementService;
    @Autowired private VppDispatchService dispatchService;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        String suffix = UUID.randomUUID().toString();
        tenantId = jdbcTemplate.queryForObject("INSERT INTO sys_tenant(name) VALUES (?) RETURNING id",
                Long.class, "IT-VPP-" + suffix);
        siteId = jdbcTemplate.queryForObject("INSERT INTO site(tenant_id,name,type) VALUES (?,?,'factory') RETURNING id",
                Long.class, tenantId, "IT-VPP-" + suffix);
        roleId = jdbcTemplate.queryForObject("INSERT INTO sys_role(tenant_id,code,name,scope) VALUES (?,'admin',?,'TENANT') RETURNING id",
                Long.class, tenantId, "IT-VPP-" + suffix);
        jdbcTemplate.update("INSERT INTO tenant_module(tenant_id,module_code,module_name,enabled) VALUES (?,'vpp','vpp',1)", tenantId);
        String username = "vpp-" + suffix;
        userId = jdbcTemplate.queryForObject("INSERT INTO sys_user(tenant_id,username,password,password_changed) VALUES (?,?,?,true) RETURNING id",
                Long.class, tenantId, username, new BCryptPasswordEncoder().encode(PASS));
        jdbcTemplate.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", userId, roleId);
        jdbcTemplate.update("INSERT INTO user_site(user_id,site_id) VALUES (?,?)", userId, siteId);
        token = data(request(HttpMethod.POST, "/api/auth/login", Map.of("username", username, "password", PASS), null), 200)
                .path("token").asText();
        TenantContext.setTenantId(tenantId);
        TenantContext.setVisibleSiteIds(Set.of(siteId));
    }

    @AfterEach
    void cleanUp() {
        TenantContext.clear();
        try {
            if (userId != null) StpUtil.logout(userId);
            jdbcTemplate.update("DELETE FROM vpp_settlement WHERE signing_id IN (SELECT id FROM vpp_signing WHERE tenant_id = ?)", tenantId);
            jdbcTemplate.update("DELETE FROM vpp_dispatch WHERE signing_id IN (SELECT id FROM vpp_signing WHERE tenant_id = ?)", tenantId);
            jdbcTemplate.update("DELETE FROM vpp_signing WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM sys_operation_log WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM user_site WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", roleId);
            jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
            jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", tenantId);
            assertEquals(0, countSignings());
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void createRejectsUnknownStatus() {
        SigningRequest req = baseReq();
        req.setStatus("foo");
        assertEquals(400, assertThrows(BusinessException.class, () -> signingService.create(req)).getCode());
        assertEquals(0, countSignings());
    }

    @Test
    void updateRejectsUnknownStatus() {
        VppSigning s = signingService.create(baseReq());
        SigningRequest upd = baseReq();
        upd.setStatus("paused");
        assertEquals(400, assertThrows(BusinessException.class, () -> signingService.update(s.getId(), upd)).getCode());
        assertEquals("signed", jdbcTemplate.queryForObject("SELECT status FROM vpp_signing WHERE id = ?", String.class, s.getId()));
    }

    @Test
    void rejectInvertedDateRange() {
        SigningRequest req = baseReq();
        // 同月倒挂也必须拒绝：结算按月校验原本会放过此类日期。
        req.setStartDate(month.atDay(20));
        req.setEndDate(month.atDay(10));
        assertEquals(400, assertThrows(BusinessException.class, () -> signingService.create(req)).getCode());
        assertEquals(0, countSignings());
        VppSigning s = signingService.create(baseReq());
        assertEquals(400, assertThrows(BusinessException.class, () -> signingService.update(s.getId(), req)).getCode());
        assertDatesUnchanged(s.getId());
    }

    @Test
    void partialServiceUpdateValidatesMergedDates() {
        VppSigning s = signingService.create(baseReq());
        SigningRequest startOnly = new SigningRequest();
        startOnly.setStartDate(month.plusMonths(2).atDay(1));
        assertEquals(400, assertThrows(BusinessException.class, () -> signingService.update(s.getId(), startOnly)).getCode());
        SigningRequest endOnly = new SigningRequest();
        endOnly.setEndDate(month.atDay(1).minusDays(1));
        assertEquals(400, assertThrows(BusinessException.class, () -> signingService.update(s.getId(), endOnly)).getCode());
        assertDatesUnchanged(s.getId());
        SigningRequest validEnd = new SigningRequest();
        validEnd.setEndDate(month.atDay(1));
        signingService.update(s.getId(), validEnd);
        assertEquals(month.atDay(1), jdbcTemplate.queryForObject("SELECT end_date FROM vpp_signing WHERE id = ?", LocalDate.class, s.getId()));
    }

    @Test
    void acceptsSignedAndDefaultStatus() {
        VppSigning s = signingService.create(baseReq());
        assertEquals("signed", s.getStatus());
        SigningRequest signed = baseReq();
        signed.setStatus("signed");
        assertEquals("signed", signingService.create(signed).getStatus());
        assertEquals("signed", signingService.update(s.getId(), signed).getStatus());
    }

    @Test
    void unknownStatusBlocksDispatchAndSettlement() {
        Long id = jdbcTemplate.queryForObject("INSERT INTO vpp_signing (tenant_id, site_id, adjustable_kw, start_date, end_date, status) "
                        + "VALUES (?, ?, 100, ?, ?, 'foo') RETURNING id", Long.class,
                tenantId, siteId, month.atDay(1), month.plusMonths(1).atEndOfMonth());
        DispatchRequest req = new DispatchRequest();
        req.setSigningId(id);
        req.setDispatchDate(month.atDay(6));
        req.setReductionKw(new BigDecimal("50"));
        req.setHours(BigDecimal.ONE);
        assertEquals(409, assertThrows(BusinessException.class, () -> dispatchService.create(req)).getCode());
        assertEquals(409, assertThrows(BusinessException.class, () -> settlementService.settle(id, month.toString())).getCode());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM vpp_dispatch WHERE signing_id = ?", Integer.class, id));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM vpp_settlement WHERE signing_id = ?", Integer.class, id));
    }

    @Test
    void httpRejectsInvalidSigningWithoutWriting() {
        TenantContext.clear();
        SigningRequest bad = baseReq();
        bad.setStatus("foo");
        data(request(HttpMethod.POST, "/api/vpp/signings", bad, token), 400);
        assertEquals(0, countSignings());
        bad.setStatus("signed");
        bad.setStartDate(month.atDay(20));
        bad.setEndDate(month.atDay(10));
        data(request(HttpMethod.POST, "/api/vpp/signings", bad, token), 400);
        assertEquals(0, countSignings());
        Long id = data(request(HttpMethod.POST, "/api/vpp/signings", baseReq(), token), 200).path("id").asLong();
        data(request(HttpMethod.PUT, "/api/vpp/signings/" + id, bad, token), 400);
        SigningRequest invalidStatus = baseReq();
        invalidStatus.setStatus("paused");
        data(request(HttpMethod.PUT, "/api/vpp/signings/" + id, invalidStatus, token), 400);
        assertDatesUnchanged(id);
        assertEquals("signed", jdbcTemplate.queryForObject("SELECT status FROM vpp_signing WHERE id = ?", String.class, id));
        assertEquals(1, countSignings());
    }

    /**
     * 复审 SEC-05：签约单价金额上界（@DecimalMax 10000 元/kW·月、100 元/kWh）——
     * 边界值放行、超界 400 且不落库。
     */
    @Test
    void httpRejectsPriceBeyondUpperBound() {
        TenantContext.clear();
        SigningRequest overCapacity = baseReq();
        overCapacity.setCapacityPricePerKw(new BigDecimal("10000.01"));
        data(request(HttpMethod.POST, "/api/vpp/signings", overCapacity, token), 400);
        SigningRequest overEnergy = baseReq();
        overEnergy.setEnergyPricePerKwh(new BigDecimal("100.01"));
        data(request(HttpMethod.POST, "/api/vpp/signings", overEnergy, token), 400);
        assertEquals(0, countSignings(), "越界单价不应落库");
        // 边界等值放行
        SigningRequest boundary = baseReq();
        boundary.setCapacityPricePerKw(new BigDecimal("10000"));
        boundary.setEnergyPricePerKwh(new BigDecimal("100"));
        data(request(HttpMethod.POST, "/api/vpp/signings", boundary, token), 200);
        assertEquals(1, countSignings());
    }

    @Test
    void httpSigningDispatchSettlementCorrectionAndTermination() {
        TenantContext.clear();
        SigningRequest req = baseReq();
        req.setCapacityPricePerKw(new BigDecimal("20"));
        req.setEnergyPricePerKwh(new BigDecimal("0.8"));
        long signingId = data(request(HttpMethod.POST, "/api/vpp/signings", req, token), 200).path("id").asLong();
        Map<String, Object> dispatch = Map.of("signingId", signingId, "dispatchDate", month.atDay(5).toString(), "reductionKw", 50, "hours", 2);
        data(request(HttpMethod.POST, "/api/vpp/dispatches", dispatch, token), 200);
        JsonNode v1 = data(request(HttpMethod.POST, "/api/vpp/settlements/" + signingId + "?period=" + month, null, token), 200);
        assertMoney("2080", v1.path("total")); // 100×20 + (50×2)×0.8
        assertEquals("reported", v1.path("baselineSource").asText());
        long billId = v1.path("id").asLong();
        data(request(HttpMethod.POST, "/api/vpp/dispatches", dispatch, token), 409);
        Map<String, Object> correction = new LinkedHashMap<>();
        correction.put("reason", "独立走查补录");
        correction.put("additions", List.of(Map.of("dispatchDate", month.atDay(6).toString(), "reductionKw", 25, "hours", 2)));
        correction.put("voidDispatchIds", List.of());
        JsonNode preview = data(request(HttpMethod.POST, "/api/vpp/settlements/" + billId + "/corrections/preview", correction, token), 200);
        assertMoney("40", preview.path("delta"));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM vpp_settlement WHERE signing_id = ?", Integer.class, signingId));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM vpp_dispatch WHERE signing_id = ?", Integer.class, signingId));
        correction.put("requestId", UUID.randomUUID().toString());
        correction.put("expectedVersion", 1);
        correction.put("inputFingerprint", preview.path("inputFingerprint").asText());
        JsonNode v2 = data(request(HttpMethod.POST, "/api/vpp/settlements/" + billId + "/corrections", correction, token), 200);
        assertEquals(2, v2.path("billVersion").asInt());
        assertMoney("2120", v2.path("total"));
        assertEquals(v1.path("baselineSource"), v2.path("baselineSource"));
        JsonNode retry = data(request(HttpMethod.POST, "/api/vpp/settlements/" + billId + "/corrections", correction, token), 200);
        assertEquals(v2.path("id").asLong(), retry.path("id").asLong());
        assertEquals(2, data(request(HttpMethod.GET, "/api/vpp/settlements/" + billId + "/versions", null, token), 200).size());
        assertEquals(List.of("superseded", "current"), jdbcTemplate.queryForList(
                "SELECT lifecycle FROM vpp_settlement WHERE signing_id = ? ORDER BY bill_version", String.class, signingId));
        assertEquals(1, data(request(HttpMethod.GET, "/api/vpp/settlements?signingId=" + signingId, null, token), 200).size());
        // 同月解约即使已更正仍冲突；下月生效则可解约，不隐式修改金额。
        data(request(HttpMethod.POST, "/api/vpp/signings/" + signingId + "/terminate",
                Map.of("effectiveDate", month.atDay(20).toString(), "reason", "同月冲突"), token), 409);
        JsonNode terminated = data(request(HttpMethod.POST, "/api/vpp/signings/" + signingId + "/terminate",
                Map.of("effectiveDate", month.plusMonths(1).atDay(1).toString(), "reason", "履约结束"), token), 200);
        assertEquals("terminated", terminated.path("status").asText());
        data(request(HttpMethod.POST, "/api/vpp/dispatches", Map.of("signingId", signingId, "dispatchDate",
                month.plusMonths(1).atDay(2).toString(), "reductionKw", 50, "hours", 1), token), 400);
    }

    private void assertDatesUnchanged(Long id) {
        assertEquals(month.atDay(1), jdbcTemplate.queryForObject("SELECT start_date FROM vpp_signing WHERE id = ?", LocalDate.class, id));
        assertEquals(month.plusMonths(1).atEndOfMonth(), jdbcTemplate.queryForObject("SELECT end_date FROM vpp_signing WHERE id = ?", LocalDate.class, id));
    }

    private int countSignings() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM vpp_signing WHERE tenant_id = ?", Integer.class, tenantId);
    }

    private SigningRequest baseReq() {
        SigningRequest req = new SigningRequest();
        req.setSiteId(siteId);
        req.setAdjustableKw(new BigDecimal("100"));
        req.setStartDate(month.atDay(1));
        req.setEndDate(month.plusMonths(1).atEndOfMonth());
        return req;
    }

    private ResponseEntity<JsonNode> request(HttpMethod method, String path, Object body, String credential) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (credential != null) headers.setBearerAuth(credential);
        return restTemplate.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private JsonNode data(ResponseEntity<JsonNode> response, int expectedStatus) {
        assertEquals(expectedStatus, response.getStatusCode().value(), String.valueOf(response.getBody()));
        assertNotNull(response.getBody());
        assertEquals(expectedStatus == 200 ? 0 : expectedStatus, response.getBody().path("code").asInt());
        return response.getBody().path("data");
    }

    private static void assertMoney(String expected, JsonNode value) {
        assertEquals(0, new BigDecimal(expected).compareTo(value.decimalValue()));
    }
}
