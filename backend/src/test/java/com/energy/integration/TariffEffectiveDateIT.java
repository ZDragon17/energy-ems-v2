package com.energy.integration;

import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.service.TariffQueryService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 复审 G-3：电价方案 effective_date 为 NULL = 「长期有效」（恒生效）。
 *
 * <p>锁定两端语义一致：前端表单提示「留空 = 长期有效」，后端选取链（实时
 * findEffectiveScheme / 快照 findEffectiveIncludingDefault）必须选中 NULL 行；
 * 且同站点存在带日期方案时，NULLS LAST 保证带日期者按正常生效日竞争。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TariffEffectiveDateIT extends AbstractIT {

    private static final long SITE_ID = 97001L;
    private static final long NULL_SCHEME_ID = 97001L;
    private static final long DATED_SCHEME_ID = 97002L;

    @Autowired
    private TariffQueryService tariffQueryService;

    private String suffix;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString();
        jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id IN (?, ?)", NULL_SCHEME_ID, DATED_SCHEME_ID);
        jdbcTemplate.update("DELETE FROM tariff_scheme WHERE id IN (?, ?)", NULL_SCHEME_ID, DATED_SCHEME_ID);
        // NULL 生效日方案（前端「留空 = 长期有效」形态）
        jdbcTemplate.update(
                "INSERT INTO tariff_scheme (id, tenant_id, site_id, name, mode, effective_date) "
                        + "VALUES (?, 1, ?, ?, 'tou', NULL)",
                NULL_SCHEME_ID, SITE_ID, "IT-NULL-" + suffix);
        jdbcTemplate.update(
                "INSERT INTO tariff_tou_period (scheme_id, period_type, start_time, end_time, price) VALUES "
                        + "(?, 'valley', '00:00'::time, '24:00'::time, 0.2)", NULL_SCHEME_ID);
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id IN (?, ?)", NULL_SCHEME_ID, DATED_SCHEME_ID);
        jdbcTemplate.update("DELETE FROM tariff_scheme WHERE id IN (?, ?)", NULL_SCHEME_ID, DATED_SCHEME_ID);
    }

    @Test
    @DisplayName("effective_date 为 NULL 的方案恒生效（长期有效）")
    void nullEffectiveDateSchemeIsAlwaysEffective() {
        TariffScheme picked = tariffQueryService.findEffectiveScheme(SITE_ID, LocalDate.of(2020, 1, 1));
        assertNotNull(picked, "NULL 生效日方案在任何账期日都应被选中（含早于当前的历史日期）");
        assertEquals(NULL_SCHEME_ID, picked.getId());
    }

    @Test
    @DisplayName("同站点存在带日期方案：带日期者按生效日竞争，NULL 行退居其后")
    void datedSchemeWinsOverNullWhenApplicable() {
        LocalDate effective = LocalDate.of(2026, 6, 1);
        jdbcTemplate.update(
                "INSERT INTO tariff_scheme (id, tenant_id, site_id, name, mode, effective_date) "
                        + "VALUES (?, 1, ?, ?, 'tou', ?)",
                DATED_SCHEME_ID, SITE_ID, "IT-DATED-" + suffix, java.sql.Date.valueOf(effective));
        jdbcTemplate.update(
                "INSERT INTO tariff_tou_period (scheme_id, period_type, start_time, end_time, price) VALUES "
                        + "(?, 'valley', '00:00'::time, '24:00'::time, 0.5)", DATED_SCHEME_ID);
        try {
            // 生效日之前：NULL（长期有效）方案生效
            TariffScheme before = tariffQueryService.findEffectiveScheme(SITE_ID, effective.minusDays(1));
            assertNotNull(before);
            assertEquals(NULL_SCHEME_ID, before.getId());
            // 生效日当天起：带日期方案按正常竞争胜出
            TariffScheme from = tariffQueryService.findEffectiveScheme(SITE_ID, effective);
            assertNotNull(from);
            assertEquals(DATED_SCHEME_ID, from.getId());
        } finally {
            jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id = ?", DATED_SCHEME_ID);
            jdbcTemplate.update("DELETE FROM tariff_scheme WHERE id = ?", DATED_SCHEME_ID);
        }
    }

    @Test
    @DisplayName("空站点在默认方案生效日之前：返回 null（NULL 行不跨站兜底）")
    void returnsNull_when_emptySiteBeforeDefaultSchemeEffective() {
        // site 97002 无站点方案；V2 默认方案（site_id=0）effective_date=2026-01-01，
        // 2000 年账期日两边都无适用方案 → null（NULL 生效日语义不改变站点归属边界）
        assertNull(tariffQueryService.findEffectiveScheme(97002L, LocalDate.of(2000, 1, 1)));
    }
}
