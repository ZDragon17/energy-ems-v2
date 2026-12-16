package com.energy.integration;

import com.energy.billing.entity.BillMonthly;
import com.energy.billing.entity.BillPayment;
import com.energy.billing.service.BillPaymentService;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.OffsetDateTime;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * W2 账单确认与收款登记（V79）状态机 IT：generated→confirmed→paid 的 CAS
 * 迁移、收款合计封账、误录删除回退与并发最后一笔竞态（账单行锁收敛）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("it")
class BillPaymentIT extends AbstractIT {

    private static final Long TENANT = 1L;
    private static final Long USER = 990001L;

    @Autowired
    private BillPaymentService paymentService;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private Long billId;

    /** 封账账期：固定取当前年月的前一个月，保证任何月份运行都满足「封账账期 < 当前账期」。 */
    private static final YearMonth CLOSED_MONTH = YearMonth.now().minusMonths(1);

    @BeforeEach
    void seed() {
        TenantContext.setTenantId(TENANT);
        TenantContext.setUserId(USER);
        Long siteId = jdbc.queryForObject(
                "INSERT INTO site(tenant_id, name, type) VALUES (?, 'it-pay-" + System.nanoTime() + "', 'factory') RETURNING id",
                Long.class, TENANT);
        billId = jdbc.queryForObject(
                "INSERT INTO bill_monthly(tenant_id, site_id, bill_month, kwh, energy_fee, demand_fee, total_fee, status) "
                        + "VALUES (?, ?, ?, 100, 60, 0, 60, 'generated') RETURNING id",
                Long.class, TENANT, siteId, CLOSED_MONTH.toString());
    }

    @AfterEach
    void cleanup() {
        if (billId != null) {
            Long siteId = jdbc.queryForObject("SELECT site_id FROM bill_monthly WHERE id = " + billId, Long.class);
            jdbc.update("DELETE FROM gl_entry WHERE site_id = ?", siteId);
            jdbc.update("DELETE FROM gl_accounting_period WHERE site_id = ?", siteId);
            jdbc.update("DELETE FROM bill_payment WHERE bill_monthly_id = ?", billId);
            jdbc.update("DELETE FROM bill_monthly WHERE id = ?", billId);
            jdbc.update("DELETE FROM site WHERE id = ?", siteId);
        }
        TenantContext.clear();
    }

    @Test
    void confirmRejectsNonGeneratedBill() {
        jdbc.update("UPDATE bill_monthly SET status='confirmed' WHERE id = " + billId);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> paymentService.confirm(billId));
        assertEquals(409, ex.getCode());
    }

    @Test
    void fullPaymentMarksBillPaid() {
        BillMonthly confirmed = paymentService.confirm(billId);
        assertEquals("confirmed", confirmed.getStatus());
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM gl_entry WHERE source_type = 'ems_monthly_bill' AND source_id = ?
                  AND site_id = ? AND tenant_id = ? AND amount = 60
                """, Integer.class, billId.toString(), confirmed.getSiteId(), TENANT));

        BillPayment p = payment(billId, "50.00", "bank", "REF-A");
        BillPayment saved = paymentService.register(billId, p);
        assertNotNull(saved.getId());
        assertEquals(USER, saved.getCreateBy());

        // 不足额：仍 confirmed
        assertEquals("confirmed", jdbc.queryForObject(
                "SELECT status FROM bill_monthly WHERE id = " + billId, String.class));

        // 第二笔补足 60：自动 paid
        paymentService.register(billId, payment(billId, "10.00", "bank", "REF-B"));
        assertEquals("paid", jdbc.queryForObject(
                "SELECT status FROM bill_monthly WHERE id = " + billId, String.class),
                "合计 ≥ totalFee 应自动置 paid");
    }

    @Test
    void closedAccountingPeriodRollsBackBillConfirmation() {
        Long siteId = jdbc.queryForObject("SELECT site_id FROM bill_monthly WHERE id = ?", Long.class, billId);
        // 账期回退口径（BusinessLedgerService.postingDate）：业务账期封账后可回退到当前账期，
        // 只有业务账期与当前账期同时封账才拒绝过账。故两期都置 closed。
        String currentMonth = YearMonth.now().toString();
        jdbc.update("""
                INSERT INTO gl_accounting_period(tenant_id, site_id, period, status)
                VALUES (?, ?, ?, 'closed'), (?, ?, ?, 'closed')
                ON CONFLICT (tenant_id, site_id, period) DO NOTHING
                """, TENANT, siteId, CLOSED_MONTH.toString(), TENANT, siteId, currentMonth);
        assertEquals(409, assertThrows(BusinessException.class, () -> paymentService.confirm(billId)).getCode());
        assertEquals("generated", jdbc.queryForObject("SELECT status FROM bill_monthly WHERE id = ?",
                String.class, billId));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM gl_entry WHERE site_id = ?", Integer.class, siteId));
    }

    @Test
    void registerRejectsDuplicateReferenceAndWrongState() {
        assertEquals(409, assertThrows(BusinessException.class,
                () -> paymentService.register(billId, payment(billId, "1.00", "bank", "REF-A"))).getCode());
        paymentService.confirm(billId);
        assertEquals(400, assertThrows(BusinessException.class,
                () -> paymentService.register(billId, payment(billId, "10000000000.00", "bank", "REF-A"))).getCode());

        paymentService.register(billId, payment(billId, "10.00", "bank", "REF-DUP"));
        BusinessException dup = assertThrows(BusinessException.class,
                () -> paymentService.register(billId, payment(billId, "1.00", "bank", "REF-DUP")));
        assertEquals(409, dup.getCode());
        assertTrue(dup.getMessage().contains("流水号"));

        paymentService.register(billId, payment(billId, "50.00", "bank", "REF-X"));
        BusinessException closed = assertThrows(BusinessException.class,
                () -> paymentService.register(billId, payment(billId, "1.00", "bank", "REF-Y")));
        assertEquals(409, closed.getCode());
        assertTrue(closed.getMessage().contains("结清"));
    }

    @Test
    void deletingAnEarlierReceiptKeepsBillPaidIfRemainingAmountCoversTotal() {
        paymentService.confirm(billId);
        BillPayment first = paymentService.register(billId, payment(billId, "50.00", "bank", "REF-1"));
        paymentService.register(billId, payment(billId, "100.00", "bank", "REF-2"));

        paymentService.delete(billId, first.getId());

        assertEquals("paid", jdbc.queryForObject(
                "SELECT status FROM bill_monthly WHERE id = ?", String.class, billId));
        assertEquals(1, paymentService.list(billId).size());
    }

    @Test
    void deleteOwnSameDayPaymentRevertsPaidToConfirmed() {
        paymentService.confirm(billId);
        BillPayment p = paymentService.register(billId, payment(billId, "60.00", "bank", "REF-E"));
        assertEquals("paid", jdbc.queryForObject(
                "SELECT status FROM bill_monthly WHERE id = " + billId, String.class));

        paymentService.delete(billId, p.getId());
        assertEquals("confirmed", jdbc.queryForObject(
                "SELECT status FROM bill_monthly WHERE id = " + billId, String.class),
                "删最后一笔应把 paid 回退 confirmed");
        // V82 起 delete = 标记撤销：行保留（审计 + request_key 永久占位），有效收款为 0
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bill_payment WHERE bill_monthly_id = " + billId + " AND revoked_at IS NULL", Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bill_payment WHERE bill_monthly_id = " + billId + " AND revoked_at IS NOT NULL", Integer.class));
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM gl_entry r JOIN gl_entry p ON r.reversal_of = p.id
                WHERE p.source_type = 'ems_bill_receipt' AND p.source_id = ? AND p.status = 'reversed'
                  AND r.amount = 60 AND r.status = 'posted'
                """, Integer.class, p.getId().toString()));
    }

    @Test
    void deleteRejectedForOtherUserOrNextDay() {
        paymentService.confirm(billId);
        BillPayment p = paymentService.register(billId, payment(billId, "10.00", "bank", "REF-F"));

        // 他人登记：拒绝
        TenantContext.setUserId(USER + 1);
        BusinessException other = assertThrows(BusinessException.class,
                () -> paymentService.delete(billId, p.getId()));
        assertEquals(403, other.getCode());

        // 回到本人但隔天：拒绝（create_time 被推到昨天）
        TenantContext.setUserId(USER);
        jdbc.update("UPDATE bill_payment SET create_time = now() - interval '2 days' WHERE id = " + p.getId());
        BusinessException stale = assertThrows(BusinessException.class,
                () -> paymentService.delete(billId, p.getId()));
        assertTrue(stale.getMessage().contains("当日"), "仅当日可删: " + stale.getMessage());
    }

    // ==================== V82：幂等（request_key）与撤销（revoked_at） ====================

    @Test
    void sameRequestKeySamePayloadReplaysExistingRowEvenAfterPaid() {
        paymentService.confirm(billId);
        // 重放必须与首次请求逐字段一致（含 paidAt），复用同一请求对象保证同 payload
        BillPayment req = payment(billId, "60.00", "bank", "REF-IDEM");
        req.setRequestKey("11111111-1111-1111-1111-111111111111");

        BillPayment first = paymentService.register(billId, req);
        assertNotNull(first.getId());
        assertEquals("paid", jdbc.queryForObject(
                "SELECT status FROM bill_monthly WHERE id = " + billId, String.class));

        // paid 账单上的同 key 重放：幂等检查先于状态门 → 返回既有行而非 409 已结清
        BillPayment replayed = paymentService.register(billId, req);
        assertEquals(first.getId(), replayed.getId(), "同 key 同 payload 重放应返回既有行");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bill_payment WHERE bill_monthly_id = " + billId, Integer.class),
                "重放不得再插一行");
        assertEquals(2, jdbc.queryForObject("""
                SELECT count(*) FROM gl_entry WHERE source_type = 'ems_bill_receipt' AND source_id = ?
                  AND site_id = ? AND amount = 60
                """, Integer.class, first.getId().toString(), first.getSiteId()));
    }

    @Test
    void sameRequestKeyDifferentPayloadRejected() {
        paymentService.confirm(billId);
        BillPayment req = payment(billId, "10.00", "bank", "REF-K1");
        req.setRequestKey("22222222-2222-2222-2222-222222222222");
        paymentService.register(billId, req);

        BillPayment divergent = payment(billId, "20.00", "bank", "REF-K1");
        divergent.setRequestKey("22222222-2222-2222-2222-222222222222");
        BusinessException conflict = assertThrows(BusinessException.class,
                () -> paymentService.register(billId, divergent));
        assertEquals(409, conflict.getCode());
        assertTrue(conflict.getMessage().contains("幂等键"), "不同 payload 复用 key 应 409: " + conflict.getMessage());
    }

    @Test
    void revokedPaymentExcludedFromSumsAndKeyStaysOccupied() {
        paymentService.confirm(billId);
        BillPayment req = payment(billId, "60.00", "bank", "REF-REV");
        req.setRequestKey("33333333-3333-3333-3333-333333333333");
        BillPayment p = paymentService.register(billId, req);
        assertEquals("paid", jdbc.queryForObject(
                "SELECT status FROM bill_monthly WHERE id = " + billId, String.class));

        // 撤销：行保留（revoked_at 非空），paid 回退 confirmed
        paymentService.delete(billId, p.getId());
        assertEquals("confirmed", jdbc.queryForObject(
                "SELECT status FROM bill_monthly WHERE id = " + billId, String.class));
        assertEquals(0, paymentService.list(billId).size(), "撤销行不进列表");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bill_payment WHERE bill_monthly_id = " + billId, Integer.class),
                "撤销行保留供幂等重放与审计");
        assertEquals(0, java.math.BigDecimal.ZERO.compareTo(jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount),0) FROM bill_payment "
                        + "WHERE bill_monthly_id = " + billId + " AND revoked_at IS NULL", java.math.BigDecimal.class)),
                "撤销行不参与合计");

        // 已撤销 key 的重放：409（key 被占用，须换新 key），不得复活旧行或再插一行
        BillPayment replayAfterRevoke = payment(billId, "60.00", "bank", "REF-REV");
        replayAfterRevoke.setRequestKey("33333333-3333-3333-3333-333333333333");
        BusinessException replay = assertThrows(BusinessException.class,
                () -> paymentService.register(billId, replayAfterRevoke));
        assertEquals(409, replay.getCode());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bill_payment WHERE bill_monthly_id = " + billId, Integer.class));

        // DB 级唯一约束同样覆盖已撤销行（撤销是永久意图标记：uq_bill_payment_request_key
        // 对含撤销行在内的全部非空 key 唯一，与服务层 409 语义一致）
        Long revokedSiteId = jdbc.queryForObject(
                "SELECT site_id FROM bill_monthly WHERE id = " + billId, Long.class);
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () ->
                jdbc.update("INSERT INTO bill_payment(tenant_id, site_id, bill_monthly_id, amount, paid_at, "
                        + "method, request_key) VALUES (?, ?, ?, 1, now(), 'bank', "
                        + "'33333333-3333-3333-3333-333333333333')", TENANT, revokedSiteId, billId));

        // 二次撤销幂等：再删一次按成功处理
        paymentService.delete(billId, p.getId());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bill_payment WHERE bill_monthly_id = " + billId, Integer.class));
    }

    /**
     * 重放时间戳回归（协调者实测发现）：客户端以非 UTC 偏移或带亚微秒精度提交，
     * PG timestamptz 以 UTC+微秒存储/读回——同一时刻的两种表示若按
     * OffsetDateTime.equals（偏移量敏感）比较会误判 payload 不一致 → 合法重放 409。
     * 修复口径：入库前 canonicalInstant（UTC+微秒截断），比较按绝对时刻。
     */
    @Test
    void replayMatchesDespiteOffsetAndSubMicroPrecision() {
        paymentService.confirm(billId);
        // 首次登记：+08:00 偏移 + 纳秒尾数（.123456789 → 入库前截断为微秒 .123456，不四舍五入）
        BillPayment first = payment(billId, "10.00", "bank", "REF-TZ");
        first.setPaidAt(OffsetDateTime.parse("2026-11-20T10:30:00.123456789+08:00"));
        first.setRequestKey("44444444-4444-4444-4444-444444444444");
        // register 返回的是新入库的行（请求对象 first 不带 id），重放命中比较的是它
        BillPayment saved = paymentService.register(billId, first);
        assertNotNull(saved.getId());
        // 按绝对时刻读回（不比字符串：PG JDBC 的 getString 用会话时区且分隔符是空格，与 UTC/'T' 无关）
        java.time.Instant stored = jdbc.queryForObject(
                "SELECT paid_at FROM bill_payment WHERE bill_monthly_id = " + billId, java.sql.Timestamp.class).toInstant();
        assertEquals(java.time.Instant.parse("2026-11-20T02:30:00.123456Z"), stored, "入库应归一化为 UTC 绝对时刻 + 微秒截断");

        // 重放 1：同一时刻换 +05:30 偏移表示，亚微秒尾数不同（.123456999 仍截断为 .123456）
        BillPayment replay = payment(billId, "10.00", "bank", "REF-TZ");
        replay.setPaidAt(OffsetDateTime.parse("2026-11-20T08:00:00.123456999+05:30"));
        replay.setRequestKey("44444444-4444-4444-4444-444444444444");
        BillPayment hit = paymentService.register(billId, replay);
        assertEquals(saved.getId(), hit.getId(), "同一时刻（不同偏移/亚微秒尾数）应命中重放");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bill_payment WHERE bill_monthly_id = " + billId, Integer.class),
                "重放不得再插一行");

        // 重放 2：相差一个微秒就是不同 payload（比较不能宽到只看秒）→ 409，且不入库
        BillPayment shifted = payment(billId, "10.00", "bank", "REF-TZ");
        shifted.setPaidAt(OffsetDateTime.parse("2026-11-20T10:30:00.123457+08:00"));
        shifted.setRequestKey("44444444-4444-4444-4444-444444444444");
        assertEquals(409, assertThrows(BusinessException.class, () -> paymentService.register(billId, shifted)).getCode());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bill_payment WHERE bill_monthly_id = " + billId, Integer.class));
    }

    /** 分别验证两笔 30.00 收款，以及同一笔 60.00 收款的并发重放。 */
    @ParameterizedTest(name = "sameRequestKey={0}")
    @ValueSource(booleans = {false, true})
    void concurrentFinalPaymentsConvergeUnderRowLock(boolean sameRequestKey) throws Exception {
        paymentService.confirm(billId);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        OffsetDateTime paidAt = OffsetDateTime.now();
        String key = java.util.UUID.randomUUID().toString();
        Callable<BillPayment> register = () -> {
            TenantContext.setTenantId(TENANT);
            TenantContext.setUserId(USER);
            TenantContext.setVisibleSiteIds(null);
            try {
                BillPayment request = payment(billId, sameRequestKey ? "60.00" : "30.00", "bank", null);
                request.setPaidAt(paidAt);
                if (sameRequestKey) request.setRequestKey(key);
                ready.countDown();
                start.await();
                return paymentService.register(billId, request);
            } finally {
                TenantContext.clear();
            }
        };
        try {
            var first = pool.submit(register);
            var second = pool.submit(register);
            assertTrue(ready.await(5, TimeUnit.SECONDS), "两个登记请求须就绪");
            start.countDown();
            assertEquals(sameRequestKey, first.get(10, TimeUnit.SECONDS).getId()
                    .equals(second.get(10, TimeUnit.SECONDS).getId()), "同一幂等键必须获得同一收款 ID");
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS), "登记线程须在清理数据前退出");
        }
        assertEquals(sameRequestKey ? 1 : 2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM bill_payment WHERE bill_monthly_id = ?", Integer.class, billId));
        assertEquals("paid", jdbc.queryForObject(
                "SELECT status FROM bill_monthly WHERE id = ?", String.class, billId));
    }

    private BillPayment payment(Long bill, String amount, String method, String reference) {
        BillPayment p = new BillPayment();
        p.setAmount(new BigDecimal(amount));
        p.setPaidAt(OffsetDateTime.now());
        p.setMethod(method);
        p.setReference(reference);
        return p;
    }
}
