package com.energy.integration;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.dashboard.service.SiteCommissioningRequest;
import com.energy.dashboard.service.SiteReadinessService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("it")
class SiteCommissioningIT extends AbstractIT {
    private static final long TENANT_ID = 1L;
    private static final long USER_ID = 72301L;

    @Autowired
    private SiteReadinessService service;

    private Long siteId;
    private Long productId;
    private String meterSn;

    @BeforeEach
    void seed() {
        TenantContext.setTenantId(TENANT_ID);
        TenantContext.setUserId(USER_ID);
        meterSn = "IT-COMMISSION-" + UUID.randomUUID();
        siteId = jdbcTemplate.queryForObject("""
                INSERT INTO site(tenant_id, name, type) VALUES (?, ?, 'factory') RETURNING id
                """, Long.class, TENANT_ID, meterSn);
        productId = jdbcTemplate.queryForObject("""
                INSERT INTO product_template(tenant_id, name, category) VALUES (?, ?, 'meter') RETURNING id
                """, Long.class, TENANT_ID, meterSn);
        meter(meterSn);
        jdbcTemplate.update("""
                INSERT INTO tariff_scheme(tenant_id, site_id, name, mode, effective_date)
                VALUES (?, ?, 'IT commissioning scheme', 'stepped', CURRENT_DATE)
                """, TENANT_ID, siteId);
        jdbcTemplate.update("""
                INSERT INTO tariff_step(scheme_id, step_index, lower_kwh, price)
                SELECT id, 1, 0, 0.8 FROM tariff_scheme WHERE site_id = ?
                """, siteId);
    }

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        jdbcTemplate.update("DELETE FROM site_commissioning WHERE site_id = ?", siteId);
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn IN (?, ?)", meterSn, meterSn + "-2");
        jdbcTemplate.update("DELETE FROM device_instance WHERE site_id = ?", siteId);
        jdbcTemplate.update("DELETE FROM product_template WHERE id = ?", productId);
        jdbcTemplate.update("DELETE FROM tariff_step WHERE scheme_id IN (SELECT id FROM tariff_scheme WHERE site_id = ?)", siteId);
        jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id IN (SELECT id FROM tariff_scheme WHERE site_id = ?)", siteId);
        jdbcTemplate.update("DELETE FROM tariff_scheme WHERE site_id = ?", siteId);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
    }

    @Test
    void requiresFreshQualifyingSamplesFromEveryMeter() {
        assertFalse(ready());
        assertEquals(409, assertThrows(BusinessException.class, () -> service.signOff(siteId, request("simulation", "notApplicable"))).getCode());
        sample(meterSn, "importKwh", -1500);
        sample(meterSn, "importKwh", 10);
        sample(meterSn, "activePower", -1);
        assertFalse(ready());
        sample(meterSn, "importKwh", -1);
        assertTrue(ready());
        meter(meterSn + "-2");
        assertFalse(ready());
        sample(meterSn + "-2", "importKwh", -2);
        assertTrue(ready());
        jdbcTemplate.update("UPDATE site SET status = 0 WHERE id = ?", siteId);
        assertFalse(ready());
    }

    @Test
    void refusesSignoffWhenTheNewestMeterReadingIsInvalidOrAmbiguous() {
        sample(meterSn, "importKwh", -3);
        jdbcTemplate.update("""
                INSERT INTO device_telemetry(time, device_sn, site_id, metric, value)
                VALUES (now() - INTERVAL '2 minutes', ?, ?, 'importKwh', -1)
                """, meterSn, siteId);
        assertFalse(ready());
        jdbcTemplate.update("""
                INSERT INTO device_telemetry(time, device_sn, site_id, metric, value)
                SELECT now() - INTERVAL '1 minute', ?, ?, 'importKwh', samples.reading
                  FROM (VALUES (124), (125)) AS samples(reading)
                """, meterSn, siteId);
        assertFalse(ready());
        sample(meterSn, "importKwh", 0);
        assertTrue(ready());
    }

    @Test
    void refusesSignoffWhenPricingWouldSkipSomeConsumption() {
        sample(meterSn, "importKwh", -1);
        jdbcTemplate.update("UPDATE tariff_step SET upper_kwh = 100 WHERE scheme_id IN (SELECT id FROM tariff_scheme WHERE site_id = ?)", siteId);
        assertFalse(ready(), "末档有上限时无法为超出部分计价");
        jdbcTemplate.update("UPDATE tariff_scheme SET mode = 'tou' WHERE site_id = ?", siteId);
        jdbcTemplate.update("""
                INSERT INTO tariff_tou_period(scheme_id, period_type, start_time, end_time, price)
                SELECT id, 'flat', '08:00', '23:59:59', 0.8 FROM tariff_scheme WHERE site_id = ?
                """, siteId);
        assertFalse(ready(), "缺少凌晨时段时签认须阻止");
        jdbcTemplate.update("""
                INSERT INTO tariff_tou_period(scheme_id, period_type, start_time, end_time, price)
                SELECT id, 'valley', '00:00', '08:00', 0.4 FROM tariff_scheme WHERE site_id = ?
                """, siteId);
        assertTrue(ready());
        jdbcTemplate.update("UPDATE tariff_tou_period SET end_time = '08:01' WHERE period_type = 'valley' "
                + "AND scheme_id IN (SELECT id FROM tariff_scheme WHERE site_id = ?)", siteId);
        assertFalse(ready(), "重叠时段不能作为可签认的价表");
    }

    @Test
    void storesIndependentEvidenceAndInvalidatesAfterConfigurationChanges() {
        sample(meterSn, "importKwh", -1);
        SiteCommissioningRequest simulation = request("simulation", "notApplicable");
        service.signOff(siteId, simulation);
        Map<String, Object> current = service.check(siteId);
        assertEquals(Boolean.TRUE, ((Map<?, ?>) current.get("simulation")).get("matchesConfig"));
        assertNull(current.get("field"));
        // 仅改费率，保持计量样本和 PCS 语义有效，单独检验旧指纹。
        jdbcTemplate.update("UPDATE tariff_step SET price = price + 0.1 WHERE scheme_id IN (SELECT id FROM tariff_scheme WHERE site_id = ?)", siteId);
        var changed = service.check(siteId);
        assertEquals(Boolean.TRUE, changed.get("ready"));
        assertEquals(Boolean.FALSE, changed.get("pcsInScope"));
        assertNotEquals(simulation.configFingerprint(), changed.get("configFingerprint"));
        var stale = assertThrows(BusinessException.class, () -> service.signOff(siteId, simulation));
        assertEquals(409, stale.getCode());
        assertEquals("验收依据已变更，请刷新后重新核对配置", stale.getMessage());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM site_commissioning WHERE site_id = ?", Integer.class, siteId),
                "旧指纹签认被拒后不得落库");

        jdbcTemplate.update("UPDATE site SET storage_power_kw = 10 WHERE id = ?", siteId);
        jdbcTemplate.update("""
                INSERT INTO device_instance(tenant_id, site_id, product_id, sn, name)
                VALUES (?, ?, (SELECT id FROM product_template WHERE category = 'pcs' AND deleted = 0 ORDER BY id LIMIT 1), ?, 'PCS')
                """, TENANT_ID, siteId, meterSn + "-PCS");
        assertTrue(ready());
        var cumulative = assertThrows(BusinessException.class, () -> service.signOff(siteId, request("field", "cumulative")));
        assertEquals(409, cumulative.getCode());
        assertEquals("现场验收要求核实 PCS 为逐次增量口径，当前收益按增量求和", cumulative.getMessage());
        service.signOff(siteId, request("field", "incremental"));
        current = service.check(siteId);
        assertEquals(Boolean.FALSE, ((Map<?, ?>) current.get("simulation")).get("matchesConfig"));
        Map<?, ?> field = (Map<?, ?>) current.get("field");
        assertEquals(true, field.get("matchesConfig"));
        assertEquals(USER_ID, field.get("signedBy"));
        assertEquals("meter-ratio-record", field.get("meteringRef"));
        assertNotNull(field.get("meterSampleAt"));
        assertEquals(2, jdbcTemplate.queryForObject("SELECT count(*) FROM site_commissioning WHERE site_id = ?", Integer.class, siteId));
    }

    @Test
    void rejectsOtherTenantEvenWithUnrestrictedSiteSet() {
        sample(meterSn, "importKwh", -1);
        SiteCommissioningRequest signoff = request("simulation", "notApplicable");
        TenantContext.setTenantId(TENANT_ID + 19);
        assertEquals(404, assertThrows(BusinessException.class, () -> service.check(siteId)).getCode());
        assertEquals(404, assertThrows(BusinessException.class, () -> service.signOff(siteId, signoff)).getCode());
    }

    private boolean ready() {
        return Boolean.TRUE.equals(service.check(siteId).get("ready"));
    }

    private SiteCommissioningRequest request(String mode, String semantics) {
        return new SiteCommissioningRequest(mode, (String) service.check(siteId).get("configFingerprint"),
                "points-record", "meter-ratio-record", "notification-record", semantics);
    }

    private void meter(String sn) {
        jdbcTemplate.update("""
                INSERT INTO device_instance(tenant_id, site_id, product_id, sn, name)
                VALUES (?, ?, ?, ?, 'IT meter')
                """, TENANT_ID, siteId, productId, sn);
    }

    private void sample(String sn, String metric, int offsetMinutes) {
        jdbcTemplate.update("""
                INSERT INTO device_telemetry(time, device_sn, site_id, metric, value)
                VALUES (now() + ? * INTERVAL '1 minute', ?, ?, ?, 123.45)
                """, offsetMinutes, sn, siteId, metric);
    }
}
