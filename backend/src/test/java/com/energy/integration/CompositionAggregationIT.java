package com.energy.integration;

import com.energy.billing.controller.BillingController;
import com.energy.common.result.Result;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 收益构成跨站点汇总回归测试（真库）。
 *
 * <p>问题：/billing/composition 的电度/需量只取了 months.get(0)，即某一个站点的月账单，
 * 而服务费却按可见站点汇总，同一卡片三项口径不一致（实测管理员看“全部”与只看单个站点的电度、
 * 需量完全相同）。应对最新账期的全部可见站点求和。用 2099 年账期造数，避免与种子账单互相干扰。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class CompositionAggregationIT extends AbstractIT {

    private static final long SITE_A = 9831L;
    private static final long SITE_B = 9832L;
    private static final String MONTH = "2099-02";

    @Autowired
    private BillingController billingController;

    @BeforeEach
    void setUp() {
        cleanup();
        jdbcTemplate.update(
                "INSERT INTO bill_monthly (tenant_id, site_id, bill_month, kwh, energy_fee, demand_fee) "
                        + "VALUES (1, ?, ?, 1000, 100.50, 10.25)", SITE_A, MONTH);
        jdbcTemplate.update(
                "INSERT INTO bill_monthly (tenant_id, site_id, bill_month, kwh, energy_fee, demand_fee) "
                        + "VALUES (1, ?, ?, 2000, 200.25, 20.50)", SITE_B, MONTH);
        // 更早的账期不应混入最新账期的汇总
        jdbcTemplate.update(
                "INSERT INTO bill_monthly (tenant_id, site_id, bill_month, kwh, energy_fee, demand_fee) "
                        + "VALUES (1, ?, '2099-01', 500, 999.00, 999.00)", SITE_A);
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("DELETE FROM bill_monthly WHERE site_id IN (?, ?)", SITE_A, SITE_B);
    }

    /** 不指定站点：电度/需量为最新账期各站点之和，账期取最新，旧账期不混入。 */
    @Test
    void compositionSumsLatestMonthAcrossSites() {
        Result<List<Map<String, Object>>> result = billingController.composition(null);
        List<Map<String, Object>> items = result.getData();

        assertEquals(3, items.size());
        assertEquals("energyFee", items.get(0).get("code"));
        assertEquals(0, new BigDecimal("300.75").compareTo((BigDecimal) items.get(0).get("value")),
                "电度应为 100.50 + 200.25，而不是单个站点");
        assertEquals("demandFee", items.get(1).get("code"));
        assertEquals(0, new BigDecimal("30.75").compareTo((BigDecimal) items.get(1).get("value")),
                "需量应为 10.25 + 20.50");
        for (Map<String, Object> item : items) {
            assertEquals(MONTH, item.get("month"), "三项都应标注最新账期");
        }
    }

    /** 指定站点：仅该站点自己的最新账期，不受其他站点影响。 */
    @Test
    void compositionForSingleSiteUsesOnlyThatSite() {
        List<Map<String, Object>> items = billingController.composition(SITE_B).getData();

        assertEquals(0, new BigDecimal("200.25").compareTo((BigDecimal) items.get(0).get("value")));
        assertEquals(0, new BigDecimal("20.50").compareTo((BigDecimal) items.get(1).get("value")));
    }
}
