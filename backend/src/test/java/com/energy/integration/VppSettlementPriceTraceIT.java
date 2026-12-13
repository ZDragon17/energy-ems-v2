package com.energy.integration;

import com.energy.vpp.entity.VppSettlement;
import com.energy.vpp.service.VppSettlementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * VPP 结算单价落库追溯集成测试（真库：Zonky PG + Flyway 全量迁移，含 V18）。
 *
 * <p>金额对账卡点要求结算金额可追溯到当时的计价口径：结算所用单价与来源必须落在
 * vpp_settlement 行里，而不只是写日志；迁移前的历史行三列为 NULL 且读取不报错。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class VppSettlementPriceTraceIT extends AbstractIT {

    private static final long SITE_ID = 9811L;
    /** 带行级单价的签约 */
    private static final long SIGNING_PRICED = 9811L;
    /** 无行级单价（历史签约）的签约 */
    private static final long SIGNING_LEGACY = 9812L;
    private static final String PERIOD = "2026-10";

    @Autowired
    private VppSettlementService settlementService;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM vpp_settlement WHERE signing_id IN (?, ?)", SIGNING_PRICED, SIGNING_LEGACY);
        jdbcTemplate.update("DELETE FROM vpp_dispatch WHERE signing_id IN (?, ?)", SIGNING_PRICED, SIGNING_LEGACY);
        jdbcTemplate.update("DELETE FROM vpp_signing WHERE id IN (?, ?)", SIGNING_PRICED, SIGNING_LEGACY);
        jdbcTemplate.update(
                "INSERT INTO vpp_signing (id, tenant_id, site_id, adjustable_kw, status, "
                        + "capacity_price_per_kw, energy_price_per_kwh) VALUES (?, 1, ?, 100, 'signed', 20, 0.8)",
                SIGNING_PRICED, SITE_ID);
        jdbcTemplate.update(
                "INSERT INTO vpp_signing (id, tenant_id, site_id, adjustable_kw, status) "
                        + "VALUES (?, 1, ?, 100, 'signed')",
                SIGNING_LEGACY, SITE_ID);
        // 一次 2 小时 50kW 的削峰调度 -> 100 kWh，让电量补偿项也走单价
        jdbcTemplate.update(
                "INSERT INTO vpp_dispatch (signing_id, dispatch_date, reduction_kw, hours) VALUES (?, DATE '2026-10-15', 50, 2)",
                SIGNING_PRICED);
    }

    /** 签约行级单价：金额按签约价算，且所用单价与来源 signing 落库。 */
    @Test
    void settlementPersistsSigningPriceAndSource() {
        VppSettlement s = settlementService.settle(SIGNING_PRICED, PERIOD);

        // 容量 100kW*20=2000，电量 100kWh*0.8=80
        assertEquals(0, new BigDecimal("2000.00").compareTo(s.getCapacityCompensation()));
        assertEquals(0, new BigDecimal("80.00").compareTo(s.getEnergyCompensation()));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT capacity_price_used, energy_price_used, price_source FROM vpp_settlement WHERE id = ?",
                s.getId());
        assertEquals(0, new BigDecimal("20").compareTo((BigDecimal) row.get("capacity_price_used")));
        assertEquals(0, new BigDecimal("0.8").compareTo((BigDecimal) row.get("energy_price_used")));
        assertEquals("signing", row.get("price_source"));

        // 经列表接口（MyBatis-Plus 全列映射）读回，字段不再依赖结算时的内存回显
        List<VppSettlement> listed = settlementService.list(SIGNING_PRICED);
        assertEquals(1, listed.size());
        assertEquals(0, new BigDecimal("20").compareTo(listed.get(0).getCapacityPriceUsed()));
        assertEquals("signing", listed.get(0).getPriceSource());
    }

    /** 历史签约无行级单价：回退旧固定价 15/0.5，来源 fallback 落库，事后能从数据本身看出用的是兜底价。 */
    @Test
    void settlementPersistsFallbackPriceAndSource() {
        VppSettlement s = settlementService.settle(SIGNING_LEGACY, PERIOD);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT capacity_price_used, energy_price_used, price_source FROM vpp_settlement WHERE id = ?",
                s.getId());
        assertEquals(0, new BigDecimal("15").compareTo((BigDecimal) row.get("capacity_price_used")));
        assertEquals(0, new BigDecimal("0.5").compareTo((BigDecimal) row.get("energy_price_used")));
        assertEquals("fallback", row.get("price_source"));
    }

    /** 迁移前的历史行三列为 NULL：列表读取不报错，字段为 null（前端显示 "--"）。 */
    @Test
    void legacyRowWithoutPriceColumnsReadsAsNull() {
        jdbcTemplate.update(
                "INSERT INTO vpp_settlement (signing_id, period, capacity_compensation, energy_compensation, total) "
                        + "VALUES (?, '2026-09', 1500, 0, 1500)", SIGNING_LEGACY);

        List<VppSettlement> listed = settlementService.list(SIGNING_LEGACY);

        assertEquals(1, listed.size());
        assertNotNull(listed.get(0).getId());
        assertNull(listed.get(0).getCapacityPriceUsed());
        assertNull(listed.get(0).getEnergyPriceUsed());
        assertNull(listed.get(0).getPriceSource());
    }
}
