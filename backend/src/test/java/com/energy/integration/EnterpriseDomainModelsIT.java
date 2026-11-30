package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 企业能源领域模型回归（V96）：九类缺口的类型字典、对象/关系/规则/事件闭环、
 * 幂等与租户隔离。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class EnterpriseDomainModelsIT extends AccessITBase {

    private static final long SITE_ID = 9701L;
    private static final long OTHER_SITE_ID = 9702L;
    private static final long OTHER_TENANT_SITE_ID = 9703L;
    private static final String ADMIN_PASSWORD = "admin123";

    private String adminToken;

    @BeforeEach
    void setUp() {
        clean();
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                        + "VALUES (?, 1, '企业模型站点A', 'factory', 1, 0)", SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                        + "VALUES (?, 1, '企业模型站点B', 'factory', 1, 0)", OTHER_SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                        + "VALUES (?, 2, '企业模型他租户站点', 'factory', 1, 0)", OTHER_TENANT_SITE_ID);
        adminToken = login("admin", ADMIN_PASSWORD);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM domain_event WHERE site_id IN (?, ?, ?)",
                SITE_ID, OTHER_SITE_ID, OTHER_TENANT_SITE_ID);
        jdbcTemplate.update("DELETE FROM domain_rule WHERE site_id IN (?, ?, ?)",
                SITE_ID, OTHER_SITE_ID, OTHER_TENANT_SITE_ID);
        jdbcTemplate.update("DELETE FROM domain_relation WHERE site_id IN (?, ?, ?)",
                SITE_ID, OTHER_SITE_ID, OTHER_TENANT_SITE_ID);
        jdbcTemplate.update("DELETE FROM domain_object WHERE site_id IN (?, ?, ?)",
                SITE_ID, OTHER_SITE_ID, OTHER_TENANT_SITE_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?, ?, ?)",
                SITE_ID, OTHER_SITE_ID, OTHER_TENANT_SITE_ID);
    }

    private Map<String, Object> objectBody(String domain, String type, String code, Map<String, Object> attrs) {
        return Map.of(
                "siteId", SITE_ID,
                "domain", domain,
                "objectType", type,
                "code", code,
                "name", code,
                "attributes", attrs);
    }

    private int create(String domain, String type, String code, Map<String, Object> attrs) {
        ResponseEntity<Map> response = post("/api/enterprise/objects",
                objectBody(domain, type, code, attrs), adminToken);
        return code(response);
    }

    private long createObject(String domain, String type, String code, Map<String, Object> attrs) {
        ResponseEntity<Map> response = post("/api/enterprise/objects",
                objectBody(domain, type, code, attrs), adminToken);
        assertEquals(0, code(response), "创建对象失败: " + response.getBody());
        return ((Number) ((Map<?, ?>) response.getBody().get("data")).get("id")).longValue();
    }

    private long createObjectAtSite(long targetSiteId, String domain, String type, String code,
                                    Map<String, Object> attrs) {
        Map<String, Object> payload = new java.util.HashMap<>(objectBody(domain, type, code, attrs));
        payload.put("siteId", targetSiteId);
        ResponseEntity<Map> response = post("/api/enterprise/objects", payload, adminToken);
        assertEquals(0, code(response), "创建对象失败: " + response.getBody());
        return ((Number) ((Map<?, ?>) response.getBody().get("data")).get("id")).longValue();
    }

    @Test
    @DisplayName("九类领域类型字典全量登记")
    void catalogCoversNineDomains() {
        ResponseEntity<Map> response = get("/api/enterprise/catalog", adminToken);
        assertEquals(0, code(response));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) response.getBody().get("data");
        assertTrue(items.stream().anyMatch(item -> "asset".equals(item.get("domain"))));
        assertTrue(items.stream().anyMatch(item -> "market".equals(item.get("domain"))));
        assertTrue(items.stream().anyMatch(item -> "finance".equals(item.get("domain"))));
        assertTrue(items.stream().anyMatch(item -> "control".equals(item.get("domain"))));
        assertTrue(items.stream().anyMatch(item -> "ota".equals(item.get("domain"))));
        assertTrue(items.stream().anyMatch(item -> "data_quality".equals(item.get("domain"))));
        assertTrue(items.stream().anyMatch(item -> "energy".equals(item.get("domain"))));
        assertTrue(items.stream().anyMatch(item -> "ai".equals(item.get("domain"))));
        assertTrue(items.stream().anyMatch(item -> "integration".equals(item.get("domain"))));
    }

    @Test
    @DisplayName("资产拓扑：变压器→断路器关系与规则评估闭环")
    void assetTopologyAndRuleEvaluation() {
        long transformerId = createObject("asset", "transformer", "TR-9701",
                Map.of("ratedKva", 1250, "voltageKv", 10));
        long breakerId = createObject("asset", "breaker", "BR-9701",
                Map.of("status", "closed", "operations", 1200));

        ResponseEntity<Map> relationResponse = post("/api/enterprise/relations", Map.of(
                "domain", "asset",
                "relationType", "electrical_connection",
                "fromObjectId", transformerId,
                "toObjectId", breakerId,
                "attributes", Map.of("phase", "ABC", "normallyOpen", false)), adminToken);
        assertEquals(0, code(relationResponse), "创建拓扑关系失败: " + relationResponse.getBody());

        ResponseEntity<Map> ruleResponse = post("/api/enterprise/rules", Map.of(
                "siteId", SITE_ID,
                "domain", "asset",
                "ruleType", "topology_integrity",
                "code", "breaker-operations",
                "name", "断路器操作次数告警",
                "expression", Map.of("field", "operations", "exceeds", 1000),
                "severity", "warn"), adminToken);
        assertEquals(0, code(ruleResponse), "创建规则失败: " + ruleResponse.getBody());

        ResponseEntity<Map> evaluated = get("/api/enterprise/rules/evaluate?domain=asset"
                + "&ruleType=topology_integrity&objectId=" + breakerId, adminToken);
        assertEquals(0, code(evaluated));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results = (List<Map<String, Object>>) evaluated.getBody().get("data");
        assertEquals(1, results.size());
        assertEquals(true, results.get(0).get("matched"));

        ResponseEntity<Map> edges = get("/api/enterprise/relations?domain=asset&objectId="
                + transformerId + "&inbound=false", adminToken);
        assertEquals(0, code(edges));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> edgeList = (List<Map<String, Object>>) edges.getBody().get("data");
        assertEquals(1, edgeList.size());
        assertEquals(breakerId, ((Number) edgeList.get(0).get("toObjectId")).longValue());
    }

    @Test
    @DisplayName("领域对象重复编码 409 + 未登记类型 400")
    void duplicateAndUnknownTypeGuards() {
        Map<String, Object> receivable = Map.of(
                "amount", 100, "currency", "CNY", "dueDate", "2026-12-31");
        createObject("finance", "receivable", "AR-9701", receivable);
        assertEquals(409, code(post("/api/enterprise/objects",
                objectBody("finance", "receivable", "AR-9701", receivable), adminToken)));
        assertEquals(400, code(post("/api/enterprise/objects", Map.of(
                "siteId", SITE_ID, "domain", "finance", "objectType", "unknown",
                "code", "AR-9702", "name", "AR-9702", "attributes", Map.of()), adminToken)));
    }

    @Test
    @DisplayName("领域事件按 eventKey 幂等且站点守卫生效")
    void eventIdempotencyAndSiteGuard() {
        long objectId = createObject("market", "ancillary_service", "REG-9701",
                Map.of("market", "ISO", "product", "frequency"));
        Map<String, Object> event = Map.of(
                "siteId", SITE_ID,
                "domain", "market",
                "eventType", "market_clearing",
                "objectId", objectId,
                "eventKey", "clear-2026-11-30-001",
                "payload", Map.of("clearedMw", 2.5));

        ResponseEntity<Map> first = post("/api/enterprise/events", event, adminToken);
        ResponseEntity<Map> second = post("/api/enterprise/events", event, adminToken);
        assertEquals(0, code(first));
        assertEquals(0, code(second));
        Object firstId = ((Map<?, ?>) first.getBody().get("data")).get("id");
        Object secondId = ((Map<?, ?>) second.getBody().get("data")).get("id");
        assertEquals(firstId, secondId);

        Map<String, Object> crossSite = Map.of(
                "siteId", OTHER_TENANT_SITE_ID,
                "domain", "market",
                "eventType", "market_clearing",
                "objectId", objectId,
                "eventKey", "clear-2026-11-30-002",
                "payload", Map.of());
        // 对象不属于该站点 → 400（与租户无关的站点一致性校验）
        assertEquals(400, code(post("/api/enterprise/events", crossSite, adminToken)));

        // 平台超管跨租户写入：数据必须落在站点所属租户（tenant 2），而不是操作者租户
        long otherTenantObject = createObjectAtSite(OTHER_TENANT_SITE_ID, "market",
                "ancillary_service", "REG-OTHER-TENANT",
                Map.of("market", "ISO", "product", "reserve"));
        Long objectTenant = jdbcTemplate.queryForObject(
                "SELECT tenant_id FROM domain_object WHERE id = ?", Long.class, otherTenantObject);
        assertEquals(2L, objectTenant, "跨租户写入应归属站点所属租户");

        Map<String, Object> otherTenantEvent = new java.util.LinkedHashMap<>();
        otherTenantEvent.put("siteId", OTHER_TENANT_SITE_ID);
        otherTenantEvent.put("domain", "market");
        otherTenantEvent.put("eventType", "market_clearing");
        otherTenantEvent.put("objectId", otherTenantObject);
        otherTenantEvent.put("eventKey", "clear-2026-11-30-003");
        otherTenantEvent.put("payload", Map.of());
        assertEquals(0, code(post("/api/enterprise/events", otherTenantEvent, adminToken)));
        Long eventTenant = jdbcTemplate.queryForObject(
                "SELECT tenant_id FROM domain_event WHERE event_key = 'clear-2026-11-30-003'",
                Long.class);
        assertEquals(2L, eventTenant, "跨租户事件应归属站点所属租户");
    }

    @Test
    @DisplayName("领域属性按类型校验，缺失必填属性被拒绝")
    void typedAttributeValidation() {
        assertEquals(400, code(post("/api/enterprise/objects", objectBody("asset", "transformer", "TR-BAD",
                Map.of("ratedKva", 100)), adminToken)));
        assertEquals(0, create("asset", "transformer", "TR-OK", Map.of("ratedKva", 100, "voltageKv", 10)));
    }

    @Test
    @DisplayName("规则只评估同站点或全局规则")
    void ruleSiteScope() {
        long objectId = createObject("asset", "transformer", "TR-SCOPE",
                Map.of("ratedKva", 2000, "voltageKv", 10));
        ResponseEntity<Map> siteRule = post("/api/enterprise/rules", Map.of(
                "siteId", SITE_ID,
                "domain", "asset",
                "ruleType", "topology_integrity",
                "code", "scope-site",
                "name", "本站点规则",
                "expression", Map.of("field", "ratedKva", "exceeds", 1000)), adminToken);
        assertEquals(0, code(siteRule));

        ResponseEntity<Map> otherSiteRule = post("/api/enterprise/rules", Map.of(
                "siteId", OTHER_SITE_ID,
                "domain", "asset",
                "ruleType", "topology_integrity",
                "code", "scope-other",
                "name", "其他站点规则",
                "expression", Map.of("field", "ratedKva", "exceeds", 1)), adminToken);
        assertEquals(0, code(otherSiteRule));

        ResponseEntity<Map> evaluated = get("/api/enterprise/rules/evaluate?domain=asset"
                + "&ruleType=topology_integrity&objectId=" + objectId, adminToken);
        assertEquals(0, code(evaluated));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> results = (List<Map<String, Object>>) evaluated.getBody().get("data");
        assertEquals(1, results.size());
        assertEquals("scope-site", results.get(0).get("code"));
    }

    @Test
    @DisplayName("过期关系不参与查询，关系可停用")
    void relationValidityAndLifecycle() {
        long from = createObject("asset", "transformer", "TR-REL", Map.of("ratedKva", 100, "voltageKv", 10));
        long to = createObject("asset", "breaker", "BR-REL",
                Map.of("status", "closed", "operations", 1));
        ResponseEntity<Map> created = post("/api/enterprise/relations", Map.of(
                "domain", "asset",
                "relationType", "electrical_connection",
                "fromObjectId", from,
                "toObjectId", to,
                "attributes", Map.of("phase", "ABC"),
                "validFrom", "2020-01-01",
                "validTo", "2020-12-31"), adminToken);
        assertEquals(0, code(created));
        long relationId = ((Number) ((Map<?, ?>) created.getBody().get("data")).get("id")).longValue();

        ResponseEntity<Map> before = get("/api/enterprise/relations?domain=asset&objectId=" + from, adminToken);
        assertEquals(0, code(before));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> empty = (List<Map<String, Object>>) before.getBody().get("data");
        assertEquals(0, empty.size());

        ResponseEntity<Map> retired = put("/api/enterprise/relations/" + relationId,
                Map.of("status", "retired"), adminToken);
        assertEquals(0, code(retired));
        assertEquals("retired", ((Map<?, ?>) retired.getBody().get("data")).get("status"));
    }

    @Test
    @DisplayName("未填生效日的重复关系被 409 拒绝（空值安全唯一键）")
    void duplicateRelationWithoutValidFromRejected() {
        long from = createObject("asset", "transformer", "TR-DUP", Map.of("ratedKva", 100, "voltageKv", 10));
        long to = createObject("asset", "breaker", "BR-DUP",
                Map.of("status", "closed", "operations", 1));
        java.util.function.Supplier<ResponseEntity<Map>> create = () -> post(
                "/api/enterprise/relations", Map.of(
                        "domain", "asset",
                        "relationType", "electrical_connection",
                        "fromObjectId", from,
                        "toObjectId", to,
                        "attributes", Map.of("phase", "ABC")), adminToken);
        assertEquals(0, code(create.get()));
        assertEquals(409, code(create.get()), "同一两端、同一生效期间的重复关系应被拒绝");
    }

    @Test
    @DisplayName("版本 CAS 冲突返回 409")
    void optimisticVersionConflict() {
        long id = createObject("asset", "transformer", "TR-CAS", Map.of("ratedKva", 100, "voltageKv", 10));
        Map<String, Object> payload = objectBody("asset", "transformer", "TR-CAS",
                Map.of("ratedKva", 200, "voltageKv", 10));
        assertEquals(0, code(put("/api/enterprise/objects/" + id + "?expectedVersion=1", payload, adminToken)));
        assertEquals(409, code(put("/api/enterprise/objects/" + id + "?expectedVersion=1", payload, adminToken)));
    }

    @Test
    @DisplayName("非超管租户管理员访问企业域接口被 403 拦截（纯平台模块）")
    void tenantAdminCannotAccessPlatformDomainApi() {
        // 构造一个租户 1 的管理员（持 admin 角色 + admin 模块），但非 SUPER_ADMIN
        jdbcTemplate.update("DELETE FROM sys_user WHERE username = 'it-tenant-admin'");
        Long userId = jdbcTemplate.queryForObject(
                "INSERT INTO sys_user (tenant_id, username, password, password_changed, status, deleted) "
                        + "VALUES (1, 'it-tenant-admin', ?, true, 1, 0) RETURNING id",
                Long.class, new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder()
                        .encode(ADMIN_PASSWORD));
        jdbcTemplate.update("DELETE FROM sys_role WHERE tenant_id = 1 AND code = 'it-admin'");
        Long adminRole = jdbcTemplate.queryForObject(
                "INSERT INTO sys_role (tenant_id, code, name, scope) "
                        + "VALUES (1, 'it-admin', 'IT 租户管理员', 'TENANT') RETURNING id", Long.class);
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (?, ?)", userId, adminRole);
        try {
            String tenantAdminToken = login("it-tenant-admin", ADMIN_PASSWORD);
            assertEquals(403, code(get("/api/enterprise/objects?siteId=" + SITE_ID, tenantAdminToken)),
                    "非超管租户管理员不应读到平台域对象");
            assertEquals(403, code(get("/api/enterprise/market/clearings?siteId=" + SITE_ID
                    + "&period=2026-11", tenantAdminToken)));
        } finally {
            jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", adminRole);
        }
    }

    @Test
    @DisplayName("事件对象与事件站点不一致返回 400")
    void eventObjectSiteMismatch() {
        long objectId = createObjectAtSite(OTHER_SITE_ID, "market", "ancillary_service", "REG-OTHER",
                Map.of("market", "ISO", "product", "reserve"));
        Map<String, Object> event = Map.of(
                "siteId", SITE_ID,
                "domain", "market",
                "eventType", "market_clearing",
                "objectId", objectId,
                "eventKey", "mismatch-001",
                "payload", Map.of());
        assertEquals(400, code(post("/api/enterprise/events", event, adminToken)));
    }
}
