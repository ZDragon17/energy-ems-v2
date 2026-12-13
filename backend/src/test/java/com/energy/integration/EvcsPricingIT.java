package com.energy.integration;

import com.energy.revenue.calc.TelemetryRevenueInput;
import com.energy.revenue.service.TelemetryRevenueInputAssembler;
import com.energy.evcs.dto.EvcsPricingRequest;
import com.energy.evcs.entity.EvcsPricing;
import com.energy.evcs.service.EvcsPricingService;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 站点充电定价读写链路集成测试（真库：Zonky PG + Flyway 全量迁移）。
 *
 * <p>覆盖：首次设置、改价失效旧行且不撞部分唯一索引、同价重复提交不增行、
 * 越界单价被 DTO 校验拒绝、收益装配器读到新价、HTTP 层权限与站点可见性。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class EvcsPricingIT extends AbstractIT {

    private static final long SITE_ID = 9801L;
    private static final long OTHER_SITE_ID = 9802L;
    private static final long PLAIN_USER_ID = 9801L;

    @Autowired
    private EvcsPricingService pricingService;

    @Autowired
    private TelemetryRevenueInputAssembler assembler;

    @Autowired
    private Validator validator;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM evcs_pricing WHERE site_id IN (?, ?)", SITE_ID, OTHER_SITE_ID);
        jdbcTemplate.update("DELETE FROM user_site WHERE user_id = ?", PLAIN_USER_ID);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", PLAIN_USER_ID);
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?, ?)", SITE_ID, OTHER_SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, '定价站点', 'evcs', 1, 0)",
                SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted) VALUES (?, 1, '他人站点', 'evcs', 1, 0)",
                OTHER_SITE_ID);
        String encoded = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("pass123");
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                        + "VALUES (?, 1, 'pricingplain', ?, '普通用户', 1, 0)", PLAIN_USER_ID, encoded);
        jdbcTemplate.update("INSERT INTO user_site (user_id, site_id) VALUES (?, ?)", PLAIN_USER_ID, SITE_ID);
    }

    /** 首次设置：无行 -> 插入一条启用行。 */
    @Test
    void firstSetInsertsOneActiveRow() {
        assertNull(pricingService.getActive(SITE_ID), "未配置时应返回 null");

        EvcsPricing row = pricingService.setPrice(SITE_ID, new BigDecimal("0.8"), new BigDecimal("0.6"));

        assertNotNull(row.getId());
        assertEquals(1, count(SITE_ID, null));
        assertEquals(1, count(SITE_ID, 1));
        EvcsPricing active = pricingService.getActive(SITE_ID);
        assertEquals(0, new BigDecimal("0.8").compareTo(active.getEnergyPrice()));
        assertEquals(0, new BigDecimal("0.6").compareTo(active.getServicePrice()));
        assertEquals(LocalDate.now(), active.getEffectiveDate());
        assertEquals(1L, active.getTenantId());
    }

    /** 改价：旧行 enabled=0 保留，新行 enabled=1，唯一索引不冲突。 */
    @Test
    void changePriceDeactivatesOldRowAndInsertsNew() {
        EvcsPricing first = pricingService.setPrice(SITE_ID, new BigDecimal("0.8000"), new BigDecimal("0.6000"));
        EvcsPricing second = pricingService.setPrice(SITE_ID, new BigDecimal("0.9000"), new BigDecimal("0.5000"));

        assertNotEquals(first.getId(), second.getId());
        assertEquals(2, count(SITE_ID, null), "历史行应保留");
        assertEquals(1, count(SITE_ID, 1), "只允许一条启用行");
        assertEquals(1, count(SITE_ID, 0));
        Integer oldEnabled = jdbcTemplate.queryForObject(
                "SELECT enabled FROM evcs_pricing WHERE id = ?", Integer.class, first.getId());
        assertEquals(0, oldEnabled);
        EvcsPricing active = pricingService.getActive(SITE_ID);
        assertEquals(second.getId(), active.getId());
        assertEquals(0, new BigDecimal("0.9").compareTo(active.getEnergyPrice()));
        // 只改服务费也算改价
        pricingService.setPrice(SITE_ID, new BigDecimal("0.9"), new BigDecimal("0.55"));
        assertEquals(3, count(SITE_ID, null));
        assertEquals(1, count(SITE_ID, 1));
    }

    /** 同价重复提交（含 scale 不同的等值）不新增行。 */
    @Test
    void samePriceDoesNotAddRow() {
        EvcsPricing first = pricingService.setPrice(SITE_ID, new BigDecimal("0.8"), new BigDecimal("0.6"));
        EvcsPricing again = pricingService.setPrice(SITE_ID, new BigDecimal("0.8000"), new BigDecimal("0.60"));

        assertEquals(first.getId(), again.getId());
        assertEquals(1, count(SITE_ID, null));
    }

    /** 站点不存在不得写入孤儿行。 */
    @Test
    void unknownSiteRejected() {
        try {
            pricingService.setPrice(987654L, new BigDecimal("0.8"), new BigDecimal("0.6"));
            throw new AssertionError("应抛 BusinessException");
        } catch (com.energy.common.exception.BusinessException e) {
            assertEquals(404, e.getCode());
        }
        assertEquals(0, count(987654L, null));
    }

    /** DTO 校验：越界、负数、小数位过多、缺失均被拒；合法值通过。 */
    @Test
    void dtoValidationRejectsOutOfRange() {
        assertTrue(violations(req(SITE_ID, "0.8", "0.6")).isEmpty(), "合法值应通过");
        assertTrue(violations(req(SITE_ID, "0", "100")).isEmpty(), "边界 0 与 100 应通过");
        assertTrue(violations(req(SITE_ID, "100.0001", "0.6")).stream()
                .anyMatch(m -> m.contains("电费单价")), "电费 >100 应被拒");
        assertTrue(violations(req(SITE_ID, "0.8", "-0.01")).stream()
                .anyMatch(m -> m.contains("服务费单价")), "服务费负数应被拒");
        assertTrue(violations(req(SITE_ID, "0.12345", "0.6")).stream()
                .anyMatch(m -> m.contains("小数最多 4 位")), "5 位小数应被拒");
        assertTrue(violations(req(SITE_ID, "1000", "0.6")).stream()
                .anyMatch(m -> m.contains("电费单价")), "4 位整数应被拒");
        assertTrue(violations(req(null, null, null)).size() >= 3, "必填缺失应被拒");
    }

    /** 未配置定价：任何日期都按 0 计（宁可少计）。 */
    @Test
    void assemblerUsesZeroWhenNeverConfigured() {
        TelemetryRevenueInput none = assembler.assemble(SITE_ID, LocalDate.of(2026, 10, 15));
        assertEquals(0, BigDecimal.ZERO.compareTo(none.chargeEnergyPrice()), "未配置按 0 计");
        assertEquals(0, BigDecimal.ZERO.compareTo(none.chargeServicePrice()));
    }

    /**
     * 改价不回溯历史：装配器按账期日取当天生效的定价行。
     *
     * <p>造数：10-01 起 0.8/0.6（后被 11-01 的新价失效，enabled=0），11-01 起 1.1/0.3。
     * 重算 10 月的日期必须仍拿到旧价，否则补算历史会被新价改写。</p>
     */
    @Test
    void priceChangeDoesNotRewriteHistory() {
        jdbcTemplate.update(
                "INSERT INTO evcs_pricing (tenant_id, site_id, energy_price, service_price, effective_date, enabled) "
                        + "VALUES (1, ?, 0.8, 0.6, DATE '2026-10-01', 0)", SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO evcs_pricing (tenant_id, site_id, energy_price, service_price, effective_date, enabled) "
                        + "VALUES (1, ?, 1.1, 0.3, DATE '2026-11-01', 1)", SITE_ID);

        // 改价前的历史日期：拿旧价（旧行虽已 enabled=0，仍是当日生效价）
        TelemetryRevenueInput october = assembler.assemble(SITE_ID, LocalDate.of(2026, 10, 15));
        assertEquals(0, new BigDecimal("0.8").compareTo(october.chargeEnergyPrice()), "10 月仍用旧价 0.8");
        assertEquals(0, new BigDecimal("0.6").compareTo(october.chargeServicePrice()));

        // 改价前一天仍旧价，生效当天起新价
        TelemetryRevenueInput lastOld = assembler.assemble(SITE_ID, LocalDate.of(2026, 10, 31));
        assertEquals(0, new BigDecimal("0.8").compareTo(lastOld.chargeEnergyPrice()));
        TelemetryRevenueInput firstNew = assembler.assemble(SITE_ID, LocalDate.of(2026, 11, 1));
        assertEquals(0, new BigDecimal("1.1").compareTo(firstNew.chargeEnergyPrice()));
        assertEquals(0, new BigDecimal("0.3").compareTo(firstNew.chargeServicePrice()));

        // 首个定价生效日之前：当时并无定价，按 0 计而不是借用后来的价
        TelemetryRevenueInput beforeAny = assembler.assemble(SITE_ID, LocalDate.of(2026, 9, 30));
        assertEquals(0, BigDecimal.ZERO.compareTo(beforeAny.chargeEnergyPrice()), "首个定价之前不借用后来价");
        assertEquals(0, BigDecimal.ZERO.compareTo(beforeAny.chargeServicePrice()));
    }

    /**
     * 经 setPrice 改价（生效日=今天）后，历史日期不受影响，今天及以后用新价；
     * 同日连续改价以后设者为准。
     */
    @Test
    void setPriceAppliesFromTodayOnly() {
        LocalDate today = LocalDate.now();
        pricingService.setPrice(SITE_ID, new BigDecimal("0.7"), new BigDecimal("0.4"));

        TelemetryRevenueInput past = assembler.assemble(SITE_ID, today.minusDays(1));
        assertEquals(0, BigDecimal.ZERO.compareTo(past.chargeEnergyPrice()), "改价前的日子不受今天定价影响");
        TelemetryRevenueInput now = assembler.assemble(SITE_ID, today);
        assertEquals(0, new BigDecimal("0.7").compareTo(now.chargeEnergyPrice()));
        assertEquals(0, new BigDecimal("0.4").compareTo(now.chargeServicePrice()));

        // 同日更正：以后设者为准，历史仍不受影响
        pricingService.setPrice(SITE_ID, new BigDecimal("1.1"), new BigDecimal("0.3"));
        assertEquals(0, new BigDecimal("1.1").compareTo(assembler.assemble(SITE_ID, today).chargeEnergyPrice()));
        assertEquals(0, BigDecimal.ZERO.compareTo(
                assembler.assemble(SITE_ID, today.minusDays(1)).chargeEnergyPrice()));
    }

    /** HTTP 层：admin 读写通；普通用户可读自己站点、不可写、读他人站点 403；越界 400。 */
    @SuppressWarnings("unchecked")
    @Test
    void httpPermissionsAndValidation() {
        HttpHeaders admin = auth(login("admin", "admin123"));
        HttpHeaders plain = auth(login("pricingplain", "pass123"));

        ResponseEntity<Map> empty = restTemplate.exchange(
                "/api/evcs/pricing?siteId=" + SITE_ID, HttpMethod.GET, new HttpEntity<>(admin), Map.class);
        assertEquals(0, empty.getBody().get("code"));
        assertNull(empty.getBody().get("data"), "未配置时 data 为 null");

        ResponseEntity<Map> put = restTemplate.exchange("/api/evcs/pricing", HttpMethod.PUT,
                new HttpEntity<>(body(SITE_ID, "0.8", "0.6"), admin), Map.class);
        assertEquals(0, put.getBody().get("code"));
        Map<String, Object> data = (Map<String, Object>) put.getBody().get("data");
        assertEquals(SITE_ID, ((Number) data.get("siteId")).longValue());

        ResponseEntity<Map> get = restTemplate.exchange(
                "/api/evcs/pricing?siteId=" + SITE_ID, HttpMethod.GET, new HttpEntity<>(plain), Map.class);
        assertEquals(0, get.getBody().get("code"), "普通用户可读自己站点");
        Map<String, Object> got = (Map<String, Object>) get.getBody().get("data");
        assertEquals(0.8, ((Number) got.get("energyPrice")).doubleValue(), 1e-9);
        assertEquals(0.6, ((Number) got.get("servicePrice")).doubleValue(), 1e-9);
        assertEquals(LocalDate.now().toString(), got.get("effectiveDate"));

        ResponseEntity<Map> plainPut = restTemplate.exchange("/api/evcs/pricing", HttpMethod.PUT,
                new HttpEntity<>(body(SITE_ID, "0.9", "0.6"), plain), Map.class);
        assertEquals(403, plainPut.getBody().get("code"), "普通用户不可写");

        ResponseEntity<Map> otherGet = restTemplate.exchange(
                "/api/evcs/pricing?siteId=" + OTHER_SITE_ID, HttpMethod.GET, new HttpEntity<>(plain), Map.class);
        assertEquals(403, otherGet.getBody().get("code"), "他人站点不可读");

        ResponseEntity<Map> bad = restTemplate.exchange("/api/evcs/pricing", HttpMethod.PUT,
                new HttpEntity<>(body(SITE_ID, "100.5", "0.6"), admin), Map.class);
        assertEquals(400, bad.getBody().get("code"), "越界单价应 400");
        assertEquals(1, count(SITE_ID, null), "被拒的请求不应落库");
    }

    private int count(long siteId, Integer enabled) {
        if (enabled == null) {
            return jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM evcs_pricing WHERE site_id = ?", Integer.class, siteId);
        }
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM evcs_pricing WHERE site_id = ? AND enabled = ?", Integer.class, siteId, enabled);
    }

    private EvcsPricingRequest req(Long siteId, String energy, String service) {
        EvcsPricingRequest r = new EvcsPricingRequest();
        r.setSiteId(siteId);
        r.setEnergyPrice(energy == null ? null : new BigDecimal(energy));
        r.setServicePrice(service == null ? null : new BigDecimal(service));
        return r;
    }

    private List<String> violations(EvcsPricingRequest r) {
        Set<ConstraintViolation<EvcsPricingRequest>> v = validator.validate(r);
        return v.stream().map(ConstraintViolation::getMessage).toList();
    }

    private String body(long siteId, String energy, String service) {
        return "{\"siteId\":" + siteId + ",\"energyPrice\":" + energy + ",\"servicePrice\":" + service + "}";
    }

    private HttpHeaders auth(String token) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("Authorization", "Bearer " + token);
        return h;
    }

    @SuppressWarnings("unchecked")
    private String login(String username, String password) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/auth/login", HttpMethod.POST,
                new HttpEntity<>("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}", h), Map.class);
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        assertNotNull(data, "登录失败");
        return (String) data.get("token");
    }
}
