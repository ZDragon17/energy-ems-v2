package com.energy.integration;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 横向扩展批次迁移语义（HORIZONTAL-SCALE-PLAN §1）：V74/V75/V77 真实脚本的迁移行为验证。
 *
 * <p>使用独立一次性 Zonky 内嵌 PG（不与 AbstractIT 的共享实例混用——后者启动即迁到最新版，
 * 无法回放「V73 时刻」的前置状态）：Flyway 从零迁移至 V73（占位符 prodBaseline=false，镜像
 * application.yml 的 spring.flyway.placeholders；全部迁移脚本仅 V73 消费这一个占位符）。
 * 随后从 classpath 读取真实 V74/V75/V77 脚本、单事务逐语句执行——任一语句失败整体回滚，
 * 与 Flyway 的原子迁移语义一致。三个脚本均无 $$ 块、字面量/注释中无分号，可按 ; 盲切。
 * 只验迁移本体语义，不启动 Spring 上下文；目标表关联列无外键（V1/V26/V70 口径），
 * 夹具用合成 id 直接插入目标表。</p>
 */
class HorizontalScaleMigrationIT {

    private static final String MIGRATION_CP = "/db/migration/";

    private static EmbeddedPostgres pg;
    private static Connection conn;

    @BeforeAll
    static void startDisposableDb() throws Exception {
        pg = EmbeddedPostgres.builder().start();
        String url = pg.getJdbcUrl("postgres", "postgres");
        Flyway flyway = Flyway.configure().dataSource(url, "postgres", "postgres")
                .locations("classpath:db/migration")
                .placeholders(Map.of("prodBaseline", "false"))
                .target("73")
                .load();
        flyway.migrate();
        assertEquals("73", flyway.info().current().getVersion().getVersion(), "一次性库必须恰好停在 V73");
        conn = DriverManager.getConnection(url, "postgres", "postgres");
    }

    @AfterAll
    static void stopDisposableDb() throws Exception {
        try {
            if (conn != null) {
                conn.close();
            }
        } finally {
            if (pg != null) {
                pg.close();
            }
        }
    }

    /** V74：ack 保留行不动；重复 active 置 recovered(dedup-merge)；NULL 键行与关联工单原样；活跃窗唯一索引生效。 */
    @Test
    void v74KeepsAckMergesDuplicateActiveLeavesNullKeysAndWorkOrdersIntact() throws Exception {
        // 两行 ack_time 都为空，且 active 的 id 更小。只有状态优先才能保留 ack。
        long dup = insertAlert(910002, "active", "NULL");
        long kept = insertAlert(910002, "ack", "NULL");
        // 另一设备同时覆盖 NULL 排尾、时间优先于 id、相同时间按 id 升序。
        long missingAckTime = insertAlert(910005, "ack", "NULL");
        long laterAck = insertAlert(910005, "ack", "TIMESTAMP '2026-01-01 10:01:00'");
        long firstAck = insertAlert(910005, "ack", "TIMESTAMP '2026-01-01 10:00:00'");
        long sameTimeAck = insertAlert(910005, "ack", "TIMESTAMP '2026-01-01 10:00:00'");
        exec("INSERT INTO alert_record(rule_id, device_id, level, status, occur_time) VALUES (910001, NULL, 'info', 'active', now())");
        exec("INSERT INTO alert_record(rule_id, device_id, level, status, occur_time) VALUES (910001, NULL, 'info', 'active', now())");
        exec("INSERT INTO work_order(tenant_id, site_id, title, alert_record_id) VALUES (1, 1, 'IT-V74-单', " + kept + ")");

        applyScript("V74__alert_dedup_unique.sql");

        Map<String, Object> keptRow = one("SELECT status, recover_reason, recover_time FROM alert_record WHERE id = " + kept);
        assertEquals("ack", keptRow.get("status"), "保留规则 (status='ack') DESC → ack 行保留且原样");
        assertNull(keptRow.get("recover_reason"), "保留行不写恢复原因");
        assertNull(keptRow.get("recover_time"), "保留行不写恢复时间");

        assertEquals("ack", one("SELECT status FROM alert_record WHERE id = " + firstAck).get("status"),
                "保留 ack_time 最早的行，同时间取 id 最小的行");
        for (long merged : List.of(dup, missingAckTime, laterAck, sameTimeAck)) {
            Map<String, Object> row = one("SELECT status, recover_reason, recover_time FROM alert_record WHERE id = " + merged);
            assertEquals("recovered", row.get("status"), "重复行应原位恢复，id=" + merged);
            assertEquals("dedup-merge", row.get("recover_reason"));
            assertNotNull(row.get("recover_time"));
        }

        assertEquals(2, scalar("SELECT count(*) FROM alert_record WHERE rule_id = 910001 AND device_id IS NULL "
                        + "AND status = 'active' AND recover_reason IS NULL"),
                "NULL 键行不参与去重：两条 NULL-device 行原样保留");

        assertEquals(1, scalar("SELECT count(*) FROM work_order WHERE alert_record_id = " + kept
                        + " AND EXISTS (SELECT 1 FROM alert_record a WHERE a.id = " + kept + " AND a.status = 'ack')"),
                "关联工单原样且引用的告警行仍在");

        assertUniqueViolation("INSERT INTO alert_record(rule_id, device_id, level, status, occur_time) "
                        + "VALUES (910001, 910002, 'info', 'active', now())", "idx_alert_active_dedup",
                "迁移后活跃窗内同 (rule,device) 第二行必须被部分唯一索引拒绝");
    }

    /** V75：存量重复 charging → 唯一索引创建失败且整体回滚（零删除、旧索引原样）；修复后迁移通过并强制每设备恰一条 charging。 */
    @Test
    void v75FailsSafeOnDuplicateChargingThenEnforcesSingleChargingRowAfterFix() throws Exception {
        scalar("INSERT INTO charge_session(tenant_id, site_id, device_id, device_sn, status, start_time) "
                + "VALUES (1, 1, 910003, 'IT-HSCALE-CHG', 'charging', now() - interval '10 minutes') RETURNING id");
        long extra = scalar("INSERT INTO charge_session(tenant_id, site_id, device_id, device_sn, status, start_time) "
                + "VALUES (1, 1, 910003, 'IT-HSCALE-CHG', 'charging', now() - interval '5 minutes') RETURNING id");

        SQLException failure = assertThrows(SQLException.class, () -> applyScript("V75__charge_session_cas.sql"),
                "存量重复 charging 行必须使唯一索引创建失败");
        assertTrue(failure.getMessage().contains("idx_charge_session_device_charging"),
                "失败必须来自唯一索引创建：" + failure.getMessage());
        assertEquals(2, scalar("SELECT count(*) FROM charge_session WHERE device_id = 910003 AND status = 'charging'"),
                "失败安全：迁移零删除，两条原始行都保留");
        assertTrue(indexExists("idx_charge_session_device_open"), "整体回滚：旧普通索引原样保留");
        assertFalse(indexExists("idx_charge_session_device_charging"), "整体回滚：唯一索引未半途遗留");

        // 运维修复：把多余的重复行置 finished（保留最早一条 charging）
        exec("UPDATE charge_session SET status = 'finished', end_time = now() WHERE id = " + extra);

        applyScript("V75__charge_session_cas.sql");
        assertEquals(1, scalar("SELECT count(*) FROM charge_session WHERE device_id = 910003 AND status = 'charging'"),
                "修复后迁移通过：每设备恰一条 charging");
        assertEquals(1, scalar("SELECT count(*) FROM charge_session WHERE device_id = 910003 AND status = 'finished'"),
                "迁移零改写：修复置入的 finished 行保持原样");
        assertFalse(indexExists("idx_charge_session_device_open"), "旧普通索引已被唯一部分索引替换");
        assertTrue(indexExists("idx_charge_session_device_charging"), "部分唯一索引在位");
        assertUniqueViolation("INSERT INTO charge_session(tenant_id, site_id, device_id, device_sn, status, start_time) "
                        + "VALUES (1, 1, 910003, 'IT-HSCALE-CHG', 'charging', now())", "idx_charge_session_device_charging",
                "迁移后每设备至多一条 charging");
    }

    /** V77：新建 outbox 表与认领索引；存量 work_order_event 行不改写、也不回填入队。 */
    @Test
    void v77CreatesOutboxWithoutEnqueuingOrRewritingLegacyEvents() throws Exception {
        exec("INSERT INTO work_order_event(order_id, action, note) VALUES (910004, 'create', 'a')");
        exec("INSERT INTO work_order_event(order_id, action, note) VALUES (910004, 'assign', 'b')");
        List<Map<String, Object>> before = rows("SELECT id, order_id, action, note, create_time "
                + "FROM work_order_event WHERE order_id = 910004 ORDER BY id");
        assertEquals(2, before.size(), "前置：两条存量事件行在位");

        applyScript("V77__workorder_event_outbox.sql");

        assertEquals(before, rows("SELECT id, order_id, action, note, create_time "
                + "FROM work_order_event WHERE order_id = 910004 ORDER BY id"), "存量事件行逐字段原样（不改写）");
        assertEquals(0, scalar("SELECT count(*) FROM work_order_event_outbox"), "新 outbox 表为空：历史事件不回填不入队");
        assertTrue(indexExists("idx_outbox_claim"), "认领部分索引在位");
    }

    // ---------- helpers ----------

    private static long insertAlert(long deviceId, String status, String ackTimeSql) throws SQLException {
        return scalar("INSERT INTO alert_record(rule_id, device_id, level, status, occur_time, ack_time) "
                + "VALUES (910001, " + deviceId + ", 'info', '" + status + "', now(), " + ackTimeSql + ") RETURNING id");
    }

    /** 单事务逐语句执行 classpath 上的真实迁移脚本：任一语句失败整体回滚（等价 Flyway 原子语义）。 */
    private static void applyScript(String file) throws Exception {
        String sql = new String(HorizontalScaleMigrationIT.class.getResourceAsStream(MIGRATION_CP + file).readAllBytes(),
                StandardCharsets.UTF_8);
        conn.setAutoCommit(false);
        try (Statement st = conn.createStatement()) {
            for (String stmt : sql.split(";")) {
                if (!stmt.isBlank()) {
                    st.execute(stmt);
                }
            }
            conn.commit();
        } catch (Exception e) {
            try {
                conn.rollback();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        } finally {
            conn.setAutoCommit(true);
        }
    }

    private static void exec(String sql) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private static long scalar(String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static Map<String, Object> one(String sql) throws SQLException {
        List<Map<String, Object>> all = rows(sql);
        assertEquals(1, all.size(), () -> "期望恰好一行: " + sql);
        return all.get(0);
    }

    private static List<Map<String, Object>> rows(String sql) throws SQLException {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            ResultSetMetaData md = rs.getMetaData();
            List<Map<String, Object>> out = new ArrayList<>();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    row.put(md.getColumnLabel(i), rs.getObject(i));
                }
                out.add(row);
            }
            return out;
        }
    }

    private static boolean indexExists(String name) throws SQLException {
        return scalar("SELECT count(*) FROM pg_indexes WHERE indexname = '" + name + "'") > 0;
    }

    private static void assertUniqueViolation(String sql, String indexName, String message) {
        SQLException e = assertThrows(SQLException.class, () -> {
            try (Statement st = conn.createStatement()) {
                st.execute(sql);
            }
        }, message);
        assertEquals("23505", e.getSQLState(), () -> "期望 unique_violation: " + e.getMessage());
        assertTrue(e.getMessage().contains(indexName), () -> "冲突必须来自 " + indexName + ": " + e.getMessage());
    }
}
