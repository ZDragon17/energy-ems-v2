package com.energy.integration;

import com.energy.dashboard.service.DashboardQueryService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 峰平谷电量构成回归测试（真库）。
 *
 * <p>问题：构成图读 MAX(bill_date) 当天账单，而设备停报的日子日账单任务会生成零电量账单，
 * 最新账单日一旦是零电量日，饼图就恒为空。口径应为“最近一个有电量的账单日”。
 * 用远期日期（2099 年）造数，避免与迁移种子的真实账单日相互干扰。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class EnergyCompositionIT extends AbstractIT {

    private static final long SITE_ID = 9821L;

    @Autowired
    private DashboardQueryService dashboardQueryService;

    @BeforeEach
    void setUp() {
        cleanup();
        // 有电量的账单日 2099-01-01：峰 10 / 平 20 / 谷 30
        jdbcTemplate.update(
                "INSERT INTO bill_daily (tenant_id, site_id, bill_date, kwh, peak_kwh, flat_kwh, valley_kwh) "
                        + "VALUES (1, ?, DATE '2099-01-01', 60, 10, 20, 30)", SITE_ID);
        // 更晚的零电量账单日 2099-01-02（无遥测日生成的零账单）
        jdbcTemplate.update(
                "INSERT INTO bill_daily (tenant_id, site_id, bill_date, kwh, peak_kwh, flat_kwh, valley_kwh) "
                        + "VALUES (1, ?, DATE '2099-01-02', 0, 0, 0, 0)", SITE_ID);
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("DELETE FROM bill_daily WHERE site_id = ?", SITE_ID);
    }

    /** 最新账单日是零电量日时，构成取最近一个有电量的账单日，而不是全零。 */
    @Test
    void compositionSkipsZeroKwhLatestBillDay() {
        List<Map<String, Object>> parts = dashboardQueryService.energyComposition();

        assertEquals(3, parts.size());
        assertEquals("峰段", parts.get(0).get("name"));
        assertEquals(10.0, ((Number) parts.get(0).get("value")).doubleValue(), 0.001);
        assertEquals(20.0, ((Number) parts.get(1).get("value")).doubleValue(), 0.001);
        assertEquals(30.0, ((Number) parts.get(2).get("value")).doubleValue(), 0.001);
    }
}
