package com.energy.integration;

import com.energy.evcs.service.ChargeSessionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 残余 368/371 收口回归（TECH-DEBT 横向扩展批次）。
 *
 * <p>缺陷机制（本 IT 的时序专门构造）：扫描器结算走 SELECT ... FOR UPDATE 锁会话行，
 * 若等锁期间另一事务提交了新正功率帧，PostgreSQL READ COMMITTED 的 EPQ 只重查
 * 被更新行、不重查 NOT EXISTS 子查询——旧实现的单条原子 UPDATE 会按旧快照误结算
 * （开发期实测 updated=1，有资损方向）。</p>
 *
 * <p>修复：ChargeSessionService.finish 拿到会话行锁后用【独立连接新快照】复查最近帧。
 * 本 IT 用独立 JDBC 连接 A 持有会话行锁 → 线程 B 跑 sessions.scan()（阻塞在行锁）→
 * 连接 C 提交新帧 → 释放 A → B 恢复后必须看到新帧、跳过结算（会话仍 charging）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false",
        "energy.telemetry.flush-interval-ms=3600000"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ChargeSettlementSnapshotIT extends AbstractIT {

    @Autowired private ChargeSessionService sessions;

    private static final long TENANT = 1L;
    private Long siteId, productId, deviceId;
    private String sn;

    @BeforeEach
    void seed() {
        sn = "IT-SNAPSHOT-" + UUID.randomUUID().toString().substring(0, 10);
        siteId = jdbcTemplate.queryForObject(
                "INSERT INTO site(tenant_id,name,type) VALUES (?,?,'evcs') RETURNING id",
                Long.class, TENANT, sn);
        productId = jdbcTemplate.queryForObject(
                "INSERT INTO product_template(tenant_id,category,name) VALUES (?,'charger',?) RETURNING id",
                Long.class, TENANT, "snap-charger-" + sn);
        deviceId = jdbcTemplate.queryForObject(
                "INSERT INTO device_instance(tenant_id,site_id,product_id,sn,name,protocol) "
                        + "VALUES (?,?,?,?,?,'mqtt') RETURNING id",
                Long.class, TENANT, siteId, productId, sn, sn);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM charge_session WHERE device_id = ?", deviceId);
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", sn);
        jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", deviceId);
        jdbcTemplate.update("DELETE FROM product_template WHERE id = ?", productId);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
    }

    @Test
    void frameCommittedWhileSettlementWaitsForRowLockBlocksSettlement() throws Exception {
        // 造一条 charging 会话（无正功率帧，具备结算资格）
        Long sessionId = jdbcTemplate.queryForObject(
                "INSERT INTO charge_session(tenant_id,site_id,device_id,device_sn,status,start_time,start_kwh) "
                        + "VALUES (?,?,?,?,'charging',now(),10) RETURNING id",
                Long.class, TENANT, siteId, deviceId, sn);

        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // A：独立连接持有会话行锁
            Future<?> holder = pool.submit(() -> {
                try (Connection c = jdbcTemplate.getDataSource().getConnection()) {
                    c.setAutoCommit(false);
                    try (Statement s = c.createStatement()) {
                        s.executeQuery("SELECT id FROM charge_session WHERE id = " + sessionId + " FOR UPDATE").next();
                    }
                    lockHeld.countDown();
                    releaseLock.await(30, TimeUnit.SECONDS);
                    c.commit();
                } catch (SQLException | InterruptedException e) {
                    throw new RuntimeException(e);
                }
            });

            if (!lockHeld.await(30, TimeUnit.SECONDS)) {
                throw new AssertionError("A 未能在 30s 内持有行锁");
            }

            // B：扫描器跑完整结算路径（将阻塞在会话行锁的 SELECT FOR UPDATE）
            Future<?> scanner = pool.submit(() -> {
                sessions.scan();
                return null;
            });

            // 等 B 真正进入行锁等待，再提交新帧
            waitForRowLockWait(sessionId);
            jdbcTemplate.update("INSERT INTO device_telemetry(time,device_sn,metric,value) VALUES (now(),?,'chargingPower',7)",
                    sn);

            releaseLock.countDown();
            holder.get(30, TimeUnit.SECONDS);
            scanner.get(30, TimeUnit.SECONDS);

            // 关键断言：B 拿锁后独立连接看到新帧，会话不得被结算
            Integer finished = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM charge_session WHERE id = ? AND status = 'finished'",
                    Integer.class, sessionId);
            assertEquals(0, finished, "等锁期间提交的新帧必须阻止结算（独立连接新快照复查）");
        } finally {
            releaseLock.countDown();
            pool.shutdownNow();
        }
    }

    /** 轮询 pg_stat_activity，等到扫描器的 SELECT ... FOR UPDATE 进入行锁等待。 */
    private void waitForRowLockWait(Long sessionId) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            Integer blocked = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                            + "AND query LIKE '%FOR UPDATE%' AND query LIKE '%charge_session%'",
                    Integer.class);
            if (blocked != null && blocked > 0) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("扫描器 SELECT FOR UPDATE 未能进入锁等待，测试时序不成立");
    }
}
