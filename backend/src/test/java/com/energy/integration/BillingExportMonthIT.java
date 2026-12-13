package com.energy.integration;

import com.energy.billing.export.BillMonthlyExcelRow;
import com.energy.billing.service.BillMonthlyService;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 月账单精确账期导出口径：month=yyyy-MM 单月导出 + 年份冲突/格式拒绝（V82 配套）。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("it")
class BillingExportMonthIT extends AbstractIT {

    private static final Long TENANT = 1L;

    @Autowired
    private BillMonthlyService monthlyService;

    private Long siteId;
    private String siteName;

    @BeforeEach
    void seed() {
        TenantContext.setTenantId(TENANT);
        siteName = "it-export-" + UUID.randomUUID();
        siteId = jdbcTemplate.queryForObject(
                "INSERT INTO site(tenant_id, name, type) VALUES (?, ?, 'factory') RETURNING id",
                Long.class, TENANT, siteName);
        // bill_month 是 VARCHAR(7)（yyyy-MM）：只能存合法账期；精确导出的反例就是相邻账期 04/06
        for (String month : List.of("2026-04", "2026-05", "2026-06")) {
            jdbcTemplate.update("INSERT INTO bill_monthly(tenant_id, site_id, bill_month, kwh, energy_fee, demand_fee, "
                    + "total_fee, status) VALUES (?, ?, ?, 100, 60, 0, 60, 'generated')", TENANT, siteId, month);
        }
    }

    @AfterEach
    void cleanup() {
        if (siteId != null) {
            jdbcTemplate.update("DELETE FROM bill_monthly WHERE site_id = ?", siteId);
            jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
        }
        TenantContext.clear();
    }

    @Test
    void exactMonthReturnsOnlyThatBill() {
        List<BillMonthlyExcelRow> rows = monthlyService.excelRows(siteId, null, "2026-05");
        assertEquals(1, rows.size(), "精确账期只导一个月，不拖入同年相邻账期（04/06）");
        assertEquals("2026-05", rows.get(0).getBillMonth());
        assertEquals(siteId, rows.get(0).getSiteId());
    }

    @Test
    void legacyYearStillReturnsWholeYear() {
        List<String> months = monthlyService.excelRows(siteId, 2026, null).stream()
                .map(BillMonthlyExcelRow::getBillMonth).collect(Collectors.toList());
        assertTrue(months.contains("2026-04"));
        assertTrue(months.contains("2026-05"));
        assertTrue(months.contains("2026-06"));
    }

    @Test
    void conflictingYearAndMonthRejected() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> monthlyService.excelRows(siteId, 2026, "2025-05"));
        assertEquals(400, error.getCode());
        assertTrue(error.getMessage().contains("不一致"));
    }

    @Test
    void consistentYearAndMonthAccepted() {
        assertEquals(1, monthlyService.excelRows(siteId, 2026, "2026-05").size());
    }

    @Test
    void invalidMonthFormatRejected() {
        for (String bad : List.of("2026-5", "26-05", "2026-13", "202605", "not-a-month")) {
            BusinessException error = assertThrows(BusinessException.class,
                    () -> monthlyService.excelRows(siteId, null, bad), bad);
            assertEquals(400, error.getCode());
            assertTrue(error.getMessage().contains("yyyy-MM"), bad + ": " + error.getMessage());
        }
    }
}
