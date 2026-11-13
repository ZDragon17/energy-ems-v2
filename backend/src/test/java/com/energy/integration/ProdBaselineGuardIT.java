package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 生产基线守卫（复核 R01/P0）：
 *
 * <p>验证实际交付的 V73 迁移脚本在 prodBaseline=true 时：停用 V2 默认凭据超管
 * （admin/admin123）并清除 V4 演示业务数据（站点/DEMO 设备/遥测/账单/告警/VPP/演示用户）；
 * prodBaseline=false 时为空操作（演示环境照常）。checksum 基于占位符替换前的原文件，
 * 两环境对同一迁移记录一致 checksum——本 IT 读取 classpath 上的真实脚本执行。</p>
 *
 * <p>注意：本 IT 在共享的内嵌 PG 上真实执行 V73 脚本（true/false 各一次），
 * 脚本自身幂等（重复执行无副作用），不污染其他用例（V4 演示段 200-202 被清后
 * 不参与其他 IT 的查询路径）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProdBaselineGuardIT extends AbstractIT {

    @Autowired
    JdbcTemplate jdbcTemplate;

    private static final String V73_SQL = "/db/migration/V73__prod_baseline_guard.sql";

    private String loadV73(String placeholderValue) throws Exception {
        String sql = new String(getClass().getResourceAsStream(V73_SQL).readAllBytes(),
                StandardCharsets.UTF_8);
        return sql.replace("${prodBaseline}", placeholderValue);
    }

    private void runV73(String placeholderValue) throws Exception {
        jdbcTemplate.execute(loadV73(placeholderValue));
    }

    /** 重放 V4 演示种子（语句级 best-effort）：恢复共享内嵌 PG 上被 V73(true) 清除的数据，
     *  避免依赖 V4 演示数据的其他 IT（站点绑定/遥测反填触发器）后续失败。
     *  V4 本体已执行不可修改：个别语句在现行 schema 上会失败（bill_daily 的
     *  peak/flat/valley 后转 NOT NULL）——恢复是 best-effort，逐语句容错。 */
    private void runV4ToRestore() throws Exception {
        String v4 = new String(getClass().getResourceAsStream("/db/migration/V4__demo_seed.sql")
                .readAllBytes(), StandardCharsets.UTF_8);
        // V4 写作时的冲突目标（如 bill_daily (site_id, bill_date)）此后被部分唯一索引
        // （uk_bill_daily_active，V34 软删改造）取代——重放语义只需「冲突即跳过」，
        // 统一泛化为无目标 ON CONFLICT DO NOTHING（V4 本体已执行，不可修改）
        v4 = v4.replaceAll("(?i)ON CONFLICT\\s*\\([^)]*\\)", "ON CONFLICT");
        for (String stmt : splitStatements(v4)) {
            try {
                jdbcTemplate.execute(stmt);
            } catch (Exception ignored) {
                // best-effort 恢复：单语句失败不中断（站点/设备/遥测/用户重建即达标）
            }
        }
    }

    /** 顶层语句分割（感知 $$ dollar-quote 与单引号字面量；V4 含 DO 块不能按分号盲切） */
    static java.util.List<String> splitStatements(String sql) {
        java.util.List<String> out = new java.util.ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inDollar = false;
        int i = 0;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (sql.startsWith("$$", i)) {
                inDollar = !inDollar;
                cur.append("$$");
                i += 2;
                continue;
            }
            if (c == '\'') {
                // 单引号字面量整体复制（含转义 ''）
                cur.append(c);
                i++;
                while (i < sql.length()) {
                    char d = sql.charAt(i);
                    cur.append(d);
                    i++;
                    if (d == '\'') {
                        break;
                    }
                }
                continue;
            }
            if (c == ';' && !inDollar) {
                String stmt = cur.toString().trim();
                if (!stmt.isEmpty()) {
                    out.add(stmt);
                }
                cur.setLength(0);
                i++;
                continue;
            }
            cur.append(c);
            i++;
        }
        String tail = cur.toString().trim();
        if (!tail.isEmpty()) {
            out.add(tail);
        }
        return out;
    }

    /** 按 V4 口径种一套演示数据（精确锚定 V4 的 id 段与前缀） */
    private void seedDemoData() {
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type) VALUES (200, 1, '宝安演示站', 'factory') ON CONFLICT DO NOTHING");
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type) VALUES (201, 1, '东莞演示站', 'factory') ON CONFLICT DO NOTHING");
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name) " +
                        "SELECT 200, 1, 200, p.id, 'DEMO-MTR-IT', 'IT 演示电表' FROM " +
                        "(SELECT id FROM product_template WHERE category='meter' AND deleted=0 ORDER BY id LIMIT 1) p " +
                        "ON CONFLICT DO NOTHING");
        jdbcTemplate.update(
                "INSERT INTO device_telemetry (time, device_sn, metric, value) " +
                        "VALUES (now(), 'DEMO-MTR-IT', 'importKwh', 100.5)");
        jdbcTemplate.update(
                "INSERT INTO bill_daily (tenant_id, site_id, bill_date, kwh, peak_kwh, flat_kwh, valley_kwh, " +
                        "energy_fee, total_fee, status, bill_version) " +
                        "VALUES (1, 200, current_date, 100, 30, 40, 30, 80.00, 80.00, 'active', 1) " +
                        "ON CONFLICT DO NOTHING");
        jdbcTemplate.update(
                "INSERT INTO alert_rule (id, tenant_id, site_id, device_id, metric, op, threshold, level, message_tpl, enabled) " +
                        "VALUES (9001, 1, 200, 200, 'soc', 'lt', 15, 'important', 'IT 演示规则', 1) " +
                        "ON CONFLICT DO NOTHING");
        jdbcTemplate.update(
                "INSERT INTO alert_record (id, tenant_id, site_id, device_id, rule_id, level, metric, value, message, status, occur_time) " +
                        "VALUES (9001, 1, 200, 200, 9001, 'important', 'soc', 12.5, 'IT 演示告警', 'recovered', now()) " +
                        "ON CONFLICT DO NOTHING");
        // 演示用户按 V4 口径锚定（demo_ops；V73 按 username 精确清除），
        // 共享内嵌 PG 中 V4 迁移已建该行 → ON CONFLICT 命中即幂等
        jdbcTemplate.update(
                "INSERT INTO sys_user (id, tenant_id, username, password, nickname, status) " +
                        "VALUES (201, 1, 'demo_ops', 'x', 'IT 演示用户', 1) ON CONFLICT DO NOTHING");
        jdbcTemplate.update("INSERT INTO user_site (user_id, site_id) VALUES (201, 200) ON CONFLICT DO NOTHING");
        // 默认超管保持启用态（模拟 V2 刚执行完的全新库）
        jdbcTemplate.update("UPDATE sys_user SET status = 1 WHERE id = 1");
    }

    private void cleanupSeeds() {
        // 只清本 IT 自建行（alert 9001 / DEMO-MTR-IT）。site 200/201、demo_ops(201)、
        // user_site(201,200) 是 V4 基线数据——JUnit 方法序不定，cleanupSeeds 若删它们，
        // FALSE 用例先跑时会把 V4 用户连密码哈希一起清掉，后续 IT 的 demo_ops 登录即失败
        jdbcTemplate.update("DELETE FROM alert_record WHERE id = 9001");
        jdbcTemplate.update("DELETE FROM alert_rule WHERE id = 9001");
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = 'DEMO-MTR-IT'");
        jdbcTemplate.update("DELETE FROM device_instance WHERE sn = 'DEMO-MTR-IT'");
    }

    @AfterEach
    void restoreDefaultAdmin() {
        // 本 IT 会停用 id=1：恢复启用，避免影响其他用例的 admin 登录
        jdbcTemplate.update("UPDATE sys_user SET status = 1 WHERE id = 1 AND username = 'admin'");
    }

    @Test
    void prodBaselineTrueDisablesDefaultAdminAndClearsDemoData() throws Exception {
        seedDemoData();

        // 前置确认：默认超管可用、演示数据在位
        Integer adminStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM sys_user WHERE id = 1", Integer.class);
        assertEquals(1, adminStatus, "前置：默认超管应为启用态");
        Integer demoSites = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM site WHERE id IN (200, 201)", Integer.class);
        assertEquals(2, demoSites, "前置：演示站点应在位");

        runV73("true");

        // 默认凭据超管被停用：默认凭据不可登录
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT status FROM sys_user WHERE id = 1 AND username = 'admin'", Integer.class),
                "prod 基线下默认超管必须被停用");

        // 演示业务数据被清除
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM site WHERE id IN (200, 201)", Integer.class), "演示站点应被清除");
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_instance WHERE sn LIKE 'DEMO-%'", Integer.class), "演示设备应被清除");
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_telemetry WHERE device_sn = 'DEMO-MTR-IT'", Integer.class), "演示遥测应被清除");
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM alert_rule WHERE id = 9001", Integer.class), "演示告警规则应被清除");
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM sys_user WHERE username = 'demo_ops'", Integer.class), "演示用户应被清除");

        // 真实客户数据不受影响：非 V4 段的数据保留（用 admin 行做代理断言——仍在表中）
        Integer admins = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM sys_user WHERE id = 1", Integer.class);
        assertEquals(1, admins, "停用 ≠ 删除：默认超管行保留（外键/审计），仅禁登录");

        // 恢复共享环境：重放 V4（幂等），让依赖演示数据的其他 IT 继续工作
        runV4ToRestore();
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM site WHERE id IN (200, 201)", Integer.class),
                "V4 重放后演示站点应恢复");
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_instance WHERE sn = 'DEMO-MTR-001'", Integer.class),
                "V4 重放后演示设备应恢复");
    }

    @Test
    void prodBaselineFalseIsNoOp() throws Exception {
        seedDemoData();
        runV73("false");

        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT status FROM sys_user WHERE id = 1", Integer.class),
                "非 prod 基线：默认超管保持启用（演示环境照常）");
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM site WHERE id IN (200, 201)", Integer.class),
                "非 prod 基线：演示数据保留");

        cleanupSeeds();
    }

    @Test
    void scriptCarriesProdPlaceholderAndSafeSeedAnchors() throws Exception {
        // 交付物静态断言（读取替换前原文）：脚本必须由占位符驱动、不得出现无守卫的范围批删
        String raw = new String(getClass().getResourceAsStream(V73_SQL).readAllBytes(),
                StandardCharsets.UTF_8);
        assertTrue(raw.contains("IF '${prodBaseline}' <> 'true'"),
                "脚本应包含 prodBaseline 守卫分支");
        assertFalse(raw.contains("DELETE FROM site WHERE id BETWEEN"),
                "不得使用范围批删（会误伤客户在自增段上的真实数据）");
        assertTrue(raw.contains("UPDATE sys_user SET status = 0 WHERE id = 1 AND username = 'admin'"),
                "必须停用默认凭据超管而非删除（外键/审计保留）");
    }
}
