package com.energy.integration;

import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V74 告警活跃窗去重（HORIZONTAL-SCALE-PLAN §8）：
 * 双评估并发 insertOnConflictSkip 恰一行 active；
 * 停报恢复 UPDATE 内联资格复验；恢复后同键可再触发（部分索引只约束活跃窗）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false",
        "energy.telemetry.flush-interval-ms=3600000"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AlertDedupRaceIT extends AbstractIT {

    @Autowired private AlertRecordMapper alertRecordMapper;

    private static final long TENANT = 1L;
    private static final long SITE = 1L;

    private Long ruleId;
    private Long deviceId;
    private Long productId;
    private String sn;

    @BeforeEach
    void seed() {
        String tag = UUID.randomUUID().toString().substring(0, 12);
        sn = "IT-DEDUP-" + tag;
        productId = jdbcTemplate.queryForObject(
                "INSERT INTO product_template(tenant_id,category,name) VALUES (?,'meter',?) RETURNING id",
                Long.class, TENANT, "dedup-meter-" + tag);
        deviceId = jdbcTemplate.queryForObject(
                "INSERT INTO device_instance(tenant_id,site_id,product_id,sn,name,protocol) "
                        + "VALUES (?,?,?,?,?,'mqtt') RETURNING id",
                Long.class, TENANT, SITE, productId, sn, sn);
        ruleId = jdbcTemplate.queryForObject(
                "INSERT INTO alert_rule(tenant_id,metric,op,threshold,level) VALUES (?,'soc','gt',20,'info') RETURNING id",
                Long.class, TENANT);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM alert_record WHERE rule_id = ?", ruleId);
        jdbcTemplate.update("DELETE FROM alert_rule WHERE id = ?", ruleId);
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", sn);
        jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", deviceId);
        jdbcTemplate.update("DELETE FROM product_template WHERE id = ?", productId);
    }

    private AlertRecord newActive(LocalDateTime at) {
        AlertRecord r = new AlertRecord();
        r.setTenantId(TENANT);
        r.setSiteId(SITE);
        r.setDeviceId(deviceId);
        r.setRuleId(ruleId);
        r.setLevel("info");
        r.setMetric("soc");
        r.setValue(new BigDecimal("55.5"));
        r.setMessage("race");
        r.setOccurTime(at);
        return r;
    }

    private int activeCount() {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM alert_record WHERE rule_id = ? AND device_id = ? AND status IN ('active','ack')",
                Integer.class, ruleId, deviceId);
    }

    /** 场景①：双评估并发插入同 (rule,device) → 恰一行 active，败者返回 0。 */
    @Test
    void concurrentInsertKeepsExactlyOneActive() throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        AtomicInteger created = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 2; i++) {
                pool.submit(() -> {
                    try {
                        barrier.await(30, TimeUnit.SECONDS);
                        int n = alertRecordMapper.insertOnConflictSkip(newActive(LocalDateTime.now()));
                        created.addAndGet(n);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertTrue(done.await(60, TimeUnit.SECONDS), "并发插入须在 60s 内完成");
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, activeCount(), "双评估并发必须恰一行 active（V74 唯一索引兜底）");
        assertEquals(1, created.get(), "恰一个调用返回 1，另一个 0");
    }

    /** 场景②：ack 行占住活跃窗 → 再触发 0 行；恢复后可再触发（窗口滑出）。 */
    @Test
    void ackedRowBlocksUntilRecovered() {
        AlertRecord first = newActive(LocalDateTime.now());
        assertEquals(1, alertRecordMapper.insertOnConflictSkip(first));
        jdbcTemplate.update("UPDATE alert_record SET status = 'ack', ack_time = now() WHERE id = ?", first.getId());
        assertEquals(0, alertRecordMapper.insertOnConflictSkip(newActive(LocalDateTime.now())), "ack 占窗，再触发跳过");
        assertEquals(1, activeCount());

        // 恢复（值回落路径语义）→ 活跃窗滑出 → 同键可再触发
        jdbcTemplate.update("UPDATE alert_record SET status = 'recovered', recover_time = now(), recover_reason = 'value' WHERE id = ?", first.getId());
        assertEquals(1, alertRecordMapper.insertOnConflictSkip(newActive(LocalDateTime.now())), "恢复后窗口滑出，可再触发");
        assertEquals(1, activeCount());
    }

    /** 场景③：停报恢复原子复验——设备在候选后恢复上报（30 分钟窗有新帧）→ 0 行，保持 active。 */
    @Test
    void timeoutRecoverySkippedWhenDeviceReportsAgain() {
        AlertRecord r = newActive(LocalDateTime.now().minusHours(2));
        assertEquals(1, alertRecordMapper.insertOnConflictSkip(r));
        // 设备停报超 30 分钟（无任何遥测行）→ 候选入选
        // 但在 UPDATE 执行前设备恢复上报：
        jdbcTemplate.update("INSERT INTO device_telemetry(time,device_sn,metric,value) VALUES (now(),?,'soc',60)",
                sn);
        int n = alertRecordMapper.recoverTimeoutAtomic(r.getId(), LocalDateTime.now());
        assertEquals(0, n, "设备已恢复上报 → 恢复必须 0 行（内联复验）");
        String status = jdbcTemplate.queryForObject("SELECT status FROM alert_record WHERE id = ?", String.class, r.getId());
        assertEquals("active", status, "告警保持 active 等值回落路径");
    }

    /** 场景④：停报超时恢复成功路径——recover_reason=timeout + 幂等（二次 0 行）。 */
    @Test
    void timeoutRecoveryWritesReasonAndIsIdempotent() {
        AlertRecord r = newActive(LocalDateTime.now().minusHours(2));
        assertEquals(1, alertRecordMapper.insertOnConflictSkip(r));
        // 无遥测行 = 停报
        assertEquals(1, alertRecordMapper.recoverTimeoutAtomic(r.getId(), LocalDateTime.now()));
        var row = jdbcTemplate.queryForMap("SELECT status, recover_reason FROM alert_record WHERE id = ?", r.getId());
        assertEquals("recovered", row.get("status"));
        assertEquals("timeout", row.get("recover_reason"));
        assertEquals(0, alertRecordMapper.recoverTimeoutAtomic(r.getId(), LocalDateTime.now()), "二次恢复 0 行（幂等）");
    }

    /** 场景⑤：null 键行不受部分索引约束（规则级告警不参与设备级去重）。 */
    @Test
    void nullDeviceRowsAreNotDeduplicated() {
        AlertRecord a = newActive(LocalDateTime.now());
        a.setDeviceId(null);
        AlertRecord b = newActive(LocalDateTime.now());
        b.setDeviceId(null);
        assertEquals(1, alertRecordMapper.insertOnConflictSkip(a));
        assertEquals(1, alertRecordMapper.insertOnConflictSkip(b), "null device 不受索引约束，两条都创建");
        List<AlertRecord> rows = alertRecordMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AlertRecord>()
                        .eq(AlertRecord::getRuleId, ruleId)
                        .isNull(AlertRecord::getDeviceId));
        assertEquals(2, rows.size());
    }
}
