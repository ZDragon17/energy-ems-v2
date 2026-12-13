package com.energy.integration;

import com.energy.common.context.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 计费任务入口站点授权（复核 R12）：
 *
 * <p>幂等复用路径（已 success 任务直接返回金额摘要）不经过 executor 内的权限检查，
 * 此前站点 A 的管理员请求 B 已成功的同账期/版本任务可拿到任务与金额摘要。
 * 修复后 runDailyBill / runMonthlyBill 在锁检查/claim/复用之前统一 assertSiteVisible。</p>
 *
 * <p>预置方式：直接 INSERT status=success 的 billing_job——本 IT 验证的是
 * 授权边界而非计费算法（严格计量口径下无基线遥测的站点会被拒绝出单，与本题无关）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BillingJobAuthzIT extends AbstractIT {

    @Autowired
    com.energy.billing.engine.BillingJobService jobService;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private static final Long SITE_A = 9001L;
    private static final Long SITE_B = 9002L;

    @BeforeEach
    void seedSiteScopedSession() {
        TenantContext.setTenantId(1L);
        TenantContext.setUserId(42L);
        // 会话只可见站点 A（非超管：可见集合非空）
        TenantContext.setVisibleSiteIds(Set.of(SITE_A));
    }

    @AfterEach
    void cleanup() {
        jdbcTemplate.update("DELETE FROM billing_job WHERE site_id IN (?, ?)", SITE_A, SITE_B);
        TenantContext.clear();
    }

    /** 直接预置已成功任务（绕开计费算法面，只构造幂等复用前置条件）。 */
    private void seedSuccessJob(String jobType, Long siteId, String period) {
        jdbcTemplate.update(
                "INSERT INTO billing_job (job_id, tenant_id, job_type, site_id, period, bill_version, " +
                        " status, result_snippet, lock_version, retry_count) " +
                        "VALUES (?, 1, ?, ?, ?, 1, 'success', 'total=123.45', 1, 0)",
                jobType + ":" + siteId + ":" + period + ":1", jobType, siteId, period);
    }

    @Test
    void dailyBillReuseOfForeignSiteRejected() {
        seedSuccessJob("daily_bill", SITE_B, "2026-11-01");
        // A 的管理员复用 B 的已成功任务 → 403，不返回金额摘要
        var e = assertThrows(SecurityException.class,
                () -> jobService.runDailyBill(SITE_B, LocalDate.of(2026, 11, 1), 1),
                "复用他站已成功日账单任务必须拒绝");
        assertTrue(e.getMessage().contains("无权访问站点"));
    }

    @Test
    void monthlyBillReuseOfForeignSiteRejected() {
        seedSuccessJob("monthly_bill", SITE_B, "2026-10");
        var e = assertThrows(SecurityException.class,
                () -> jobService.runMonthlyBill(SITE_B, "2026-10", 1),
                "复用他站已成功月账单任务必须拒绝");
        assertTrue(e.getMessage().contains("无权访问站点"));
    }

    @Test
    void ownSiteStillIdempotent() {
        seedSuccessJob("daily_bill", SITE_A, "2026-11-02");
        // 本站复用保持幂等（返回同一已成功任务记录，金额摘要可见）
        var record = assertDoesNotThrow(() -> jobService.runDailyBill(SITE_A, LocalDate.of(2026, 11, 2), 1));
        assertEquals("success", record.getStatus(), "已成功任务应被幂等复用");
        assertEquals("total=123.45", record.getResultSnippet());
    }
}
