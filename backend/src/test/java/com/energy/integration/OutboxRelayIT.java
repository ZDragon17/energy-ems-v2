package com.energy.integration;

import com.energy.workorder.mapper.WorkOrderOutboxMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V77 工单 outbox 认领/租约/重试真值表（HORIZONTAL-SCALE-PLAN §8）。
 * bus 关闭（relay 组件缺席）直测 mapper 语义：SKIP LOCKED 并发认领不重复、
 * 令牌 CAS 写回、退避调度、parked 清扫与人工重放。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OutboxRelayIT extends AbstractIT {

    @Autowired private WorkOrderOutboxMapper outbox;

    private static final long TENANT = 1L;
    private static final long SITE = 1L;
    private static final long ORDER = 9001L;

    @BeforeEach
    void seed() {
        // 清历史残留（同 ORDER 复用）
        jdbcTemplate.update("DELETE FROM work_order_event_outbox WHERE order_id = ?", ORDER);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM work_order_event_outbox WHERE order_id = ?", ORDER);
    }

    private long insertRow(String action) {
        outbox.insertOutbox(ORDER, TENANT, SITE, action, "{\"id\":" + ORDER + "}", false);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM work_order_event_outbox WHERE order_id = ? ORDER BY id DESC LIMIT 1",
                Long.class, ORDER);
    }

    /** 基线：bus 关闭写入即标已发布（published_at 非空），不进中继。 */
    @Test
    void busOffWriteIsImmediatelyPublished() {
        outbox.insertOutbox(ORDER, TENANT, SITE, "create", "{}", true);
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT publish_state, published_at, publish_attempts FROM work_order_event_outbox WHERE order_id = ?",
                ORDER);
        assertNotNull(row.get("published_at"), "bus 关闭：写入即标已发布");
        assertEquals(0, ((Number) row.get("publish_attempts")).intValue());
    }

    /** 认领：pending 行被认领 → attempts+1、租约+令牌写回；同 token 可见（RETURNING）。 */
    @Test
    void claimMarksAttemptsAndLease() {
        long id = insertRow("create");
        UUID token = UUID.randomUUID();
        List<Map<String, Object>> batch = outbox.claimBatch(token);
        assertEquals(1, batch.size());
        assertEquals(id, ((Number) batch.get(0).get("id")).longValue());
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT publish_attempts, claimed_until, claim_token, published_at FROM work_order_event_outbox WHERE id = ?",
                id);
        assertEquals(1, ((Number) row.get("publish_attempts")).intValue());
        assertNotNull(row.get("claimed_until"));
        assertNotNull(row.get("claim_token"));
        assertNull(row.get("published_at"));
    }

    /** 并发认领不重复：双线程各持 token 屏障齐发，10 行恰被领一次（SKIP LOCKED）。 */
    @Test
    void concurrentClaimsNeverDuplicate() throws Exception {
        for (int i = 0; i < 10; i++) {
            insertRow("note" + i);
        }
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        var total = new java.util.concurrent.atomic.AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> a = pool.submit(() -> claimAll(barrier, total));
            Future<?> b = pool.submit(() -> claimAll(barrier, total));
            a.get(60, TimeUnit.SECONDS);
            b.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(10, total.get(), "10 行恰被认领一次（SKIP LOCKED 互斥）");
        int pending = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM work_order_event_outbox WHERE order_id = ? AND published_at IS NULL "
                        + "AND (claimed_until IS NULL OR claimed_until < now())", Integer.class, ORDER);
        assertEquals(0, pending, "全部行都在租约内（未被重复认领）");
    }

    private void claimAll(java.util.concurrent.CyclicBarrier barrier,
                          java.util.concurrent.atomic.AtomicInteger total) {
        try {
            barrier.await(30, TimeUnit.SECONDS);
            while (true) {
                List<Map<String, Object>> batch = outbox.claimBatch(UUID.randomUUID());
                if (batch.isEmpty()) {
                    return;
                }
                total.addAndGet(batch.size());
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 令牌 CAS：他实例接管（token 换新）后旧持有者写回 0 行。 */
    @Test
    void staleTokenWriteIsRejected() {
        long id = insertRow("create");
        UUID oldToken = UUID.randomUUID();
        outbox.claimBatch(oldToken);
        // 模拟租约过期后他实例接管
        jdbcTemplate.update("UPDATE work_order_event_outbox SET claimed_until = now() - interval '1 second' "
                + "WHERE id = ?", id);
        UUID newToken = UUID.randomUUID();
        outbox.claimBatch(newToken);
        assertEquals(0, outbox.markPublished(id, oldToken), "旧令牌写回必须 0 行");
        assertEquals(1, outbox.markPublished(id, newToken), "现持有者写回成功");
    }

    /** 续租双校验（F2）：令牌对但租约已过期 → 0 行。 */
    @Test
    void renewRequiresUnexpiredLease() {
        long id = insertRow("create");
        UUID token = UUID.randomUUID();
        outbox.claimBatch(token);
        assertEquals(1, outbox.renewLease(id, token), "租约内续租成功");
        jdbcTemplate.update("UPDATE work_order_event_outbox SET claimed_until = now() - interval '1 second' "
                + "WHERE id = ?", id);
        assertEquals(0, outbox.renewLease(id, token), "租约过期续租 0 行（F2 双校验）");
    }

    /** 残余 369 收口：发送前复验——租约在 renew 之后过期（挂起超窗口）→ assert 0 行。 */
    @Test
    void preSendLeaseRecheckRejectsExpiredLeaseAndStaleToken() {
        long id = insertRow("create");
        UUID token = UUID.randomUUID();
        outbox.claimBatch(token);
        // 租约未被 renew 覆盖前就在本测试中重现"renew 后挂起至过期"
        assertEquals(1, outbox.renewLease(id, token), "续租成功");
        assertEquals(1, outbox.assertLeaseValid(id, token), "续租有效期内复验通过");
        jdbcTemplate.update("UPDATE work_order_event_outbox SET claimed_until = now() - interval '1 second' "
                + "WHERE id = ?", id);
        assertEquals(0, outbox.assertLeaseValid(id, token), "租约过期后发送前复验必须拒绝");
        // 令牌被他实例换走也应拒绝
        jdbcTemplate.update("UPDATE work_order_event_outbox SET claimed_until = now() + interval '60 seconds', "
                + "claim_token = ? WHERE id = ?", UUID.randomUUID(), id);
        assertEquals(0, outbox.assertLeaseValid(id, token), "令牌失配后发送前复验必须拒绝");
    }

    /** 失败退避：scheduleRetry 后 next_attempt_at 被推迟 → 认领不到；令牌清空。 */
    @Test
    void retryBackoffDefersNextClaim() {
        long id = insertRow("create");
        UUID token = UUID.randomUUID();
        outbox.claimBatch(token);
        assertEquals(1, outbox.scheduleRetry(id, token));
        List<Map<String, Object>> again = outbox.claimBatch(UUID.randomUUID());
        assertTrue(again.isEmpty(), "退避期内不可再认领");
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT next_attempt_at, claim_token FROM work_order_event_outbox WHERE id = ?", id);
        assertNotNull(row.get("next_attempt_at"));
        assertNull(row.get("claim_token"), "退避行令牌清空");
    }

    /** parked 清扫（F1）：attempts≥20 且租约失效 → parked；有效租约的在途行豁免。 */
    @Test
    void sweepParksExhaustedRowsOnlyAfterLeaseExpiry() {
        long expiredId = insertRow("create");
        long leasedId = insertRow("assign");
        // 两行都推到 attempts=20
        jdbcTemplate.update("UPDATE work_order_event_outbox SET publish_attempts = 20 WHERE order_id = ?", ORDER);
        // expiredId：无租约；leasedId：有效租约（未来 90s）
        jdbcTemplate.update("UPDATE work_order_event_outbox SET claimed_until = now() - interval '1 second' "
                + "WHERE id = ?", expiredId);
        jdbcTemplate.update("UPDATE work_order_event_outbox SET claimed_until = now() + interval '90 seconds' "
                + "WHERE id = ?", leasedId);
        assertEquals(1, outbox.sweepParked(), "只有租约失效的第 20 次行被置 parked");
        assertEquals("parked", jdbcTemplate.queryForObject(
                "SELECT publish_state FROM work_order_event_outbox WHERE id = ?", String.class, expiredId));
        assertEquals("pending", jdbcTemplate.queryForObject(
                "SELECT publish_state FROM work_order_event_outbox WHERE id = ?", String.class, leasedId),
                "持有有效租约的在途行不被清扫撤销（F1）");
        assertTrue(outbox.claimBatch(UUID.randomUUID()).isEmpty(), "parked 行和在途行都不再认领");
    }

    /** 人工重放：仅 parked 行可重放并重置预算；pending 行重放 0 行。 */
    @Test
    void replayResetsOnlyParkedRows() {
        long parkedId = insertRow("create");
        long pendingId = insertRow("assign");
        jdbcTemplate.update("UPDATE work_order_event_outbox SET publish_state = 'parked', publish_attempts = 20 "
                + "WHERE id = ?", parkedId);
        assertEquals(1, outbox.replay(parkedId), "parked 行可重放");
        assertEquals(0, outbox.replay(pendingId), "pending 行不可重放");
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT publish_state, publish_attempts, claim_token, next_attempt_at "
                        + "FROM work_order_event_outbox WHERE id = ?", parkedId);
        assertEquals("pending", row.get("publish_state"));
        assertEquals(0, ((Number) row.get("publish_attempts")).intValue(), "预算重置");
        assertNull(row.get("claim_token"), "旧令牌撤销");
        assertNull(row.get("next_attempt_at"));
    }
}
