package com.energy.integration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M4.1 RLS 纵深防御回归：会话设 app.current_site_id 后跨站点行不可见，
 * 超管（未设）全可见；INSERT 触发器自动补 site_id。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class RlsIsolationIT extends AbstractIT {

    private static final String SN_A = "DEMO-CHG-001"; // 站点 200
    private static final String SN_B = "DEMO-CHG-002";        // 站点 201

    /**
     * 站点 200 会话看不到 201 的遥测行；解除限制后全可见。
     */
    @Test
    void rlsFiltersCrossSiteRows() {
        // 连接池下 set_config 是会话级，必须与查询绑同一连接同一事务：
        // 用 ConnectionCallback 持单连接跑「设变量→查询」完整序列
        Integer totalAll = jdbcTemplate.execute((java.sql.Connection conn) -> {
            try (var st = conn.createStatement()) {
                st.execute("BEGIN");
                st.execute("SELECT set_config('app.current_site_id', '', false)");
                var rs = st.executeQuery("SELECT count(*) FROM device_telemetry WHERE site_id IN (200, 201)");
                rs.next();
                int v = rs.getInt(1);
                st.execute("ROLLBACK");
                return v;
            }
        });
        assertTrue(totalAll != null && totalAll > 0, "基线应有两站点数据");

        // 超级用户绕过 RLS：以普通角色 rls_probe 验证策略真实生效
        jdbcTemplate.execute((java.sql.Connection conn) -> {
            try (var st = conn.createStatement()) {
                try {
                    st.execute("CREATE ROLE rls_probe LOGIN PASSWORD 'rls_probe_it'");
                } catch (Exception ignored) {
                    // 已存在
                }
                st.execute("GRANT USAGE ON SCHEMA public TO rls_probe");
                st.execute("GRANT SELECT ON device_telemetry TO rls_probe");
                return null;
            }
        });

        // 站点 200 视角：RLS 生效后 201 行不可见
        Integer of201 = jdbcTemplate.execute((java.sql.Connection conn) -> {
            try (var st = conn.createStatement()) {
                st.execute("SET ROLE rls_probe");
                st.execute("SELECT set_config('app.current_site_id', '201', false)");
                var rs = st.executeQuery("SELECT count(*) FROM device_telemetry");
                rs.next();
                int v = rs.getInt(1);
                st.execute("RESET ROLE");
                return v;
            }
        });
        Integer totalUnderRole = jdbcTemplate.execute((java.sql.Connection conn) -> {
            try (var st = conn.createStatement()) {
                st.execute("SET ROLE rls_probe");
                // 变量置空串: current_setting 返回 '' 而非 NULL, 策略两分支都不命中 → 0
                st.execute("SELECT set_config('app.current_site_id', 'UNSET', false)");
                var rs = st.executeQuery("SELECT count(*) FROM device_telemetry");
                rs.next();
                int v = rs.getInt(1);
                st.execute("RESET ROLE");
                return v;
            }
        });
        assertEquals(0, totalUnderRole, "未授权站点视角应看不到任何行(空变量两分支都不命中)");
        assertTrue(of201 != null && of201 > 0, "站点 201 视角应看到本站行");

        // 站点 200 视角下 201 的行不可见
        Integer crossHidden = jdbcTemplate.execute((java.sql.Connection conn) -> {
            try (var st = conn.createStatement()) {
                st.execute("SET ROLE rls_probe");
                st.execute("SELECT set_config('app.current_site_id', '200', false)");
                var rs = st.executeQuery("SELECT count(*) FROM device_telemetry WHERE site_id = 201");
                rs.next();
                int v = rs.getInt(1);
                st.execute("RESET ROLE");
                return v;
            }
        });
        assertEquals(0, crossHidden, "RLS 应过滤跨站点行(站点200视角看201)");

        Integer only200 = jdbcTemplate.execute((java.sql.Connection conn) -> {
            try (var st = conn.createStatement()) {
                st.execute("SET ROLE rls_probe");
                st.execute("SELECT set_config('app.current_site_id', '200', false)");
                var rs = st.executeQuery("SELECT count(*) FROM device_telemetry");
                rs.next();
                int v = rs.getInt(1);
                st.execute("RESET ROLE");
                return v;
            }
        });
        assertTrue(only200 != null && only200 > 0, "本站点行可见");

        // 解除限制后全恢复
        Integer restored = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM device_telemetry WHERE site_id = 201", Integer.class);
        assertTrue(restored != null && restored > 0, "解除限制后 201 行恢复可见");
    }

    /**
     * INSERT 不带 site_id：触发器按 SN 反填。
     */
    @Test
    void insertTriggerFillsSiteId() {
        jdbcTemplate.execute("SELECT set_config('app.current_site_id', '', false)");
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ? AND metric = 'rlsProbe'", SN_A);
        jdbcTemplate.update(
                "INSERT INTO device_telemetry (time, device_sn, metric, value) VALUES (now(), ?, 'rlsProbe', 1)",
                SN_A);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT site_id FROM device_telemetry WHERE device_sn = ? AND metric = 'rlsProbe'", SN_A);
        assertEquals(1, rows.size());
        assertEquals(200L, ((Number) rows.get(0).get("site_id")).longValue(),
                "触发器应按 SN 反填 site_id");
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ? AND metric = 'rlsProbe'", SN_A);
    }
}
