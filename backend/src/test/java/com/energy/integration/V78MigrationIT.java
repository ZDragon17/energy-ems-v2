package com.energy.integration;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 门⑥major 补强：V78「存量行回填 webhook」承诺的迁移级验证。
 *
 * <p>AlertChannelTypeIT.v78BackfillsExistingRowsToWebhook 只验证了「新插入行取列
 * DEFAULT webhook」，插入行从未经历迁移——本 IT 复用 HorizontalScaleMigrationIT 的
 * 一次性库模式：迁到 V77（V78 前一刻）→ 造无 type 列时代的存量行 → 执行真实 V78
 * 脚本 → 断言存量行被 UPDATE 回填为 webhook（而非仅靠 DEFAULT）。</p>
 */
class V78MigrationIT {

    private static EmbeddedPostgres pg;
    private static Connection conn;

    @BeforeAll
    static void startDisposableDb() throws Exception {
        pg = EmbeddedPostgres.builder().start();
        String url = pg.getJdbcUrl("postgres", "postgres");
        Flyway flyway = Flyway.configure().dataSource(url, "postgres", "postgres")
                .locations("classpath:db/migration")
                .placeholders(Map.of("prodBaseline", "false"))
                .target("77")
                .load();
        flyway.migrate();
        assertEquals("77", flyway.info().current().getVersion().getVersion(), "一次性库必须恰好停在 V77");
        conn = DriverManager.getConnection(url, "postgres", "postgres");
    }

    @AfterAll
    static void stopDisposableDb() throws Exception {
        if (conn != null) conn.close();
        if (pg != null) pg.close();
    }

    @Test
    void v78MigratesPreExistingRowsToWebhook() throws Exception {
        long legacyId;
        try (Statement st = conn.createStatement()) {
            var rs = st.executeQuery("INSERT INTO alert_channel(tenant_id, name, url, min_level, enabled, secret) "
                    + "VALUES (401, 'it-v78-legacy', 'https://example.com/hook', 'important', 1, 's') RETURNING id");
            rs.next();
            legacyId = rs.getLong(1);
        }
        applyScript("V78__alert_channel_type.sql");
        try (Statement st = conn.createStatement()) {
            var rs = st.executeQuery("SELECT type FROM alert_channel WHERE id = " + legacyId);
            rs.next();
            assertEquals("webhook", rs.getString(1), "V78 前的存量行应被 UPDATE 显式回填为 webhook（门⑥major）");
            // 迁移后再插入（无 type）走 DEFAULT，两条路径都锁定
            st.execute("INSERT INTO alert_channel(tenant_id, name, url, min_level, enabled) "
                    + "VALUES (401, 'it-v78-new', 'https://example.com/hook2', 'info', 1)");
            var rs2 = st.executeQuery("SELECT type FROM alert_channel WHERE tenant_id = 401 AND name = 'it-v78-new'");
            rs2.next();
            assertEquals("webhook", rs2.getString(1), "迁移后新行走列 DEFAULT webhook");
        }
    }

    private static void applyScript(String file) throws Exception {
        String sql = new String(V78MigrationIT.class
                .getResourceAsStream("/db/migration/" + file).readAllBytes(), StandardCharsets.UTF_8);
        // 整脚本单次 execute：PgJDBC 自行按分号切分多语句（同一事务），
        // 避免盲切破坏字符串字面量——V78 的 COMMENT 里有 {"recipients":[...]} 含分号。
        try (Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }
}
