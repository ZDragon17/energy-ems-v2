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
 * 收益构成回归测试（真库，F2）。
 *
 * <p>口径：/billing/composition 的 energyFee/demandFee/serviceFee 三项数值必须来自同月同
 * 可见站点 {@code revenue_daily} 的 arbitrage_fee / demand_save_fee / service_fee，
 * 与月账单的购电成本（energy_fee/demand_fee）无关。因此本测试故意让成本与收益取
 * 完全不同的数字：若实现仍读月账单成本，断言必然失败。</p>
 *
 * <p>用 2099 年账期造数，避免与种子/其他用例互相干扰；2099-03 收益与 2099-01 账单
 * 用于证明月份选择沿用“最新月账单所在月”，不混入相邻账期。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class CompositionAggregationIT extends AbstractIT {

    private static final long SITE_A = 9831L;
    private static final long SITE_B = 9832L;
    private static final long SITE_C = 9833L;
    private static final String MONTH = "2099-02";

    @Autowired
    private BillingController billingController;

    @BeforeEach
    void setUp() {
        cleanup();
        // 月账单：仅用于定义“最新账期”；金额与收益刻意不同，防止旧实现用成本冒充收益仍通过
        insertMonthlyBill(SITE_A, MONTH, "1000", "100.50", "10.25");
        insertMonthlyBill(SITE_B, MONTH, "2000", "200.25", "20.50");
        insertMonthlyBill(SITE_C, MONTH, "500", "50.00", "5.00");
        // 更早账期不应混入最新账期的汇总
        insertMonthlyBill(SITE_A, "2099-01", "500", "999.00", "999.00");

        // 收益：站点 A / B 在同月有真实收益，站点 C 无收益（验证“未生成收益”返回 0）
        insertRevenue(SITE_A, "2099-02-10", "111.11", "0.00", "222.22");
        insertRevenue(SITE_B, "2099-02-11", "333.33", "555.55", "0.00");
        // 相邻月份收益不进入 2099-02 汇总
        insertRevenue(SITE_A, "2099-03-01", "777.77", "777.77", "777.77");
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("DELETE FROM revenue_daily WHERE site_id IN (?, ?, ?)", SITE_A, SITE_B, SITE_C);
        jdbcTemplate.update("DELETE FROM bill_monthly WHERE site_id IN (?, ?, ?)", SITE_A, SITE_B, SITE_C);
    }

    private void insertMonthlyBill(long siteId, String month, String kwh, String energy, String demand) {
        jdbcTemplate.update(
                "INSERT INTO bill_monthly (tenant_id, site_id, bill_month, kwh, energy_fee, demand_fee) "
                        + "VALUES (1, ?, ?, ?, ?, ?)",
                siteId, month, new BigDecimal(kwh), new BigDecimal(energy), new BigDecimal(demand));
    }

    private void insertRevenue(long siteId, String date, String arbitrage, String demandSave, String service) {
        jdbcTemplate.update(
                "INSERT INTO revenue_daily (tenant_id, site_id, revenue_date, arbitrage_fee, demand_save_fee, "
                        + "charge_fee, service_fee, total) VALUES (1, ?, ?, ?, ?, 0, ?, 0)",
                siteId, java.sql.Date.valueOf(date), new BigDecimal(arbitrage),
                new BigDecimal(demandSave), new BigDecimal(service));
    }

    /** 不指定站点：三项 = 最新账期可见站点 revenue_daily 之和，与月账单成本无关。 */
    @Test
    void compositionReadsRevenueNotMonthlyCost() {
        Result<List<Map<String, Object>>> result = billingController.composition(null);
        List<Map<String, Object>> items = result.getData();

        assertEquals(3, items.size());
        assertEquals("energyFee", items.get(0).get("code"));
        assertEquals(0, new BigDecimal("444.44").compareTo((BigDecimal) items.get(0).get("value")),
                "套利收益应为 111.11 + 333.33（revenue_daily），而不是月账单电度成本 300.75");
        assertEquals("demandFee", items.get(1).get("code"));
        assertEquals(0, new BigDecimal("555.55").compareTo((BigDecimal) items.get(1).get("value")),
                "需量管理收益应为 0 + 555.55（revenue_daily），而不是月账单需量成本 30.75");
        assertEquals("serviceFee", items.get(2).get("code"));
        assertEquals(0, new BigDecimal("222.22").compareTo((BigDecimal) items.get(2).get("value")),
                "服务费应为 222.22 + 0");
        for (Map<String, Object> item : items) {
            assertEquals(MONTH, item.get("month"), "三项都应标注最新账期");
        }
    }

    /** 指定站点：仅该站点的同月收益，不受其他站点/相邻月份影响。 */
    @Test
    void compositionForSingleSiteIsolated() {
        List<Map<String, Object>> items = billingController.composition(SITE_B).getData();

        assertEquals(0, new BigDecimal("333.33").compareTo((BigDecimal) items.get(0).get("value")));
        assertEquals(0, new BigDecimal("555.55").compareTo((BigDecimal) items.get(1).get("value")));
        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) items.get(2).get("value")));
    }

    /** 该月未生成收益：三项为 0（不拿成本填充），本月账期仍来自最新月账单。 */
    @Test
    void compositionReturnsZeroWhenNoRevenueRows() {
        List<Map<String, Object>> items = billingController.composition(SITE_C).getData();

        for (Map<String, Object> item : items) {
            assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) item.get("value")),
                    "无收益数据时不得回退成本: " + item.get("code"));
            assertEquals(MONTH, item.get("month"));
        }
    }
}
