package com.energy.integration;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.billing.service.BillScheduleService;
import com.energy.common.context.TenantContext;
import com.energy.device.service.TelemetryAggRefreshService;
import com.fasterxml.jackson.databind.JsonNode;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.ApplicationContext;
import org.springframework.http.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 第11～13站：真实HTTP/PG计算链、启动条件及需求变化/缺数故障；非真实设备或容器联调。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false", "energy.strategy.eval-enabled=false",
        "energy.strategy.execute-enabled=false", "energy.command.ack-timeout-scan-enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ComputedPointWalkthroughIT extends AbstractIT {
    private static final String PASS = "formula-walkthrough-pass";
    private static final LocalDateTime DAY = LocalDateTime.of(2026, 4, 1, 0, 0);
    @Autowired private ApplicationContext context;
    @Autowired private Flyway flyway;
    @Autowired private com.energy.common.spi.TenantModuleProvider tenantModuleProvider;
    // 生产刷新任务无关闭属性；仅替换调度，取数/解析器/SQL refresh均保持真实。
    @MockitoBean private TelemetryAggRefreshService refreshScheduler;
    private final List<Long> tenants = new ArrayList<>();
    private Long tenant, otherTenant, site, admin, reader, unbound, foreign;
    private String suffix, sn, secondSn, adminToken, readerToken, unboundToken, foreignToken;

    @BeforeEach
    void fixture() {
        TenantContext.clear();
        suffix = UUID.randomUUID().toString().replace("-", "");
        tenant = newTenant();
        otherTenant = newTenant();
        site = newSite(tenant);
        Long foreignSite = newSite(otherTenant);
        admin = user(tenant, "admin", site, true);
        reader = user(tenant, "reader", site, false);
        unbound = user(tenant, "unbound", null, false);
        foreign = user(otherTenant, "foreign", foreignSite, true);
        adminToken = login("admin" + suffix);
        readerToken = login("reader" + suffix);
        unboundToken = login("unbound" + suffix);
        foreignToken = login("foreign" + suffix);
        sn = "IT-FORMULA-A-" + suffix;
        secondSn = "IT-FORMULA-B-" + suffix;
        Long product = jdbcTemplate.queryForObject("SELECT MIN(id) FROM product_template WHERE deleted=0", Long.class);
        assertNotNull(product, "迁移应提供共享产品模板");
        for (String serial : List.of(sn, secondSn)) {
            jdbcTemplate.update("INSERT INTO device_instance(tenant_id,site_id,product_id,sn,name) VALUES (?,?,?,?,?)",
                    tenant, site, product, serial, serial);
        }
        assertEquals(false, jdbcTemplate.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname='timescaledb')", Boolean.class),
                "本实验明确使用普通PG物化视图分支，非Timescale连续聚合");
    }

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        try {
            if (sn != null) jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn IN (?,?)", sn, secondSn);
            for (Long t : tenants) {
                for (Long u : jdbcTemplate.queryForList("SELECT id FROM sys_user WHERE tenant_id=?", Long.class, t)) StpUtil.logout(u);
                jdbcTemplate.update("DELETE FROM computed_point WHERE tenant_id=?", t);
                jdbcTemplate.update("DELETE FROM device_instance WHERE tenant_id=?", t);
                jdbcTemplate.update("DELETE FROM sys_operation_log WHERE user_id IN (SELECT id FROM sys_user WHERE tenant_id=?)", t);
                jdbcTemplate.update("DELETE FROM user_site WHERE user_id IN (SELECT id FROM sys_user WHERE tenant_id=?)", t);
                jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id IN (SELECT id FROM sys_user WHERE tenant_id=?)", t);
                jdbcTemplate.update("DELETE FROM sys_user WHERE tenant_id=?", t);
                jdbcTemplate.update("DELETE FROM sys_role WHERE tenant_id=?", t);
                jdbcTemplate.update("DELETE FROM site WHERE tenant_id=?", t);
                jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id=?", t);
                jdbcTemplate.update("DELETE FROM sys_tenant WHERE id=?", t);
            }
            refresh(); // 清掉物化视图中的本例行，不留下已删除fixture的派生数据。
        } finally { TenantContext.clear(); }
    }

    @Test
    void hourlyAggregationPrecedesAstEvaluationAndCombinesDevices() {
        frame(sn, "demoImport", "2", DAY.plusMinutes(5));
        frame(sn, "demoImport", "8", DAY.plusMinutes(35));
        frame(secondSn, "demoImport", "10", DAY.plusMinutes(10));
        frame(sn, "demoExport", "1", DAY.plusMinutes(5));
        frame(sn, "demoExport", "3", DAY.plusMinutes(35));
        frame(secondSn, "demoExport", "2", DAY.plusMinutes(10));
        refresh();
        create("net", "({demoImport}-{demoExport})*2+1", "hour", "SUM");
        create("ratio", "{demoImport}/{demoExport}", "hour", "SUM");
        money("29", values("net", DAY, DAY.plusHours(1)).get(0).path("value"));
        money("3.33", values("ratio", DAY, DAY.plusHours(1)).get(0).path("value"));
        // (2+8+10)/(1+3+2)，不是逐拍比值之和；AST优先级与跨设备聚合分别生效。
    }

    @Test
    void zeroMissingAndCompletelyAbsentHoursAreDifferent() {
        frame(sn, "demoImport", "10", DAY);
        frame(sn, "demoExport", "0", DAY);
        frame(sn, "demoImport", "5", DAY.plusHours(1));
        frame(sn, "demoExport", "1", DAY.plusHours(2));
        refresh();
        create("net", "{demoImport}-{demoExport}", "hour", "SUM");
        create("ratio", "{demoImport}/{demoExport}", "hour", "SUM");
        JsonNode net = values("net", DAY, DAY.plusHours(4));
        assertEquals(3, net.size(), "所有引用全缺的第4小时不在union，不额外补桶");
        money("10", net.get(0).path("value"));
        assertTrue(noValue(net.get(1)));
        assertTrue(noValue(net.get(2)));
        assertTrue(noValue(values("ratio", DAY, DAY.plusHours(1)).get(0)), "零是值，但除零结果null");
    }

    @Test
    void dailyFoldRequires24HoursAndFloorsTheRequestedStart() {
        seedDay();
        create("daily", "{demoImport}-{demoExport}", "day", "SUM");
        JsonNode exact = values("daily", DAY, DAY.plusDays(2));
        assertEquals(2, exact.size());
        money("192", exact.get(0).path("value"));
        assertTrue(noValue(exact.get(1)), "完全无数据日仍输出一个null日桶");
        money("192", values("daily", DAY.plusHours(8), DAY.plusDays(1)).get(0).path("value"),
                "当前起点向下对齐，会包含请求开始前的小时，明确记录而不改变既有口径");
        assertEquals(0, values("daily", DAY.plusHours(8), DAY.plusHours(20)).size());
    }

    @Test
    void invalidSyntaxDayAvgAndDuplicateCodesAreRejectedWithoutExtraRows() {
        expect(HttpMethod.POST, "/api/computed-points", point("bad", "{demoImport}+", "hour", "SUM"), adminToken, 400);
        expect(HttpMethod.POST, "/api/computed-points", point("badAvg", "{demoImport}", "day", "AVG"), adminToken, 400);
        assertEquals(0L, pointCount());
        create("net", "{demoImport}", "hour", "SUM");
        expect(HttpMethod.POST, "/api/computed-points", point("net", "{demoExport}", "hour", "SUM"), adminToken, 409);
        assertEquals(1L, pointCount());
    }

    @Test
    void referencesAreRawMetricsAndConstantBehaviorDependsOnPeriod() {
        frame(sn, "demoImport", "10", DAY);
        refresh();
        create("BASE", "{demoImport}", "hour", "SUM");
        create("nested", "{BASE}+{demoImport}", "hour", "SUM");
        create("self", "{self}+{demoImport}", "hour", "SUM");
        create("constant", "2+3", "hour", "SUM");
        create("constantDay", "2+3", "day", "SUM");
        money("10", values("BASE", DAY, DAY.plusHours(1)).get(0).path("value"));
        assertTrue(noValue(values("nested", DAY, DAY.plusHours(1)).get(0)));
        assertTrue(noValue(values("self", DAY, DAY.plusHours(1)).get(0)), "没有递归求值，也没有环检测");
        assertEquals(0, values("constant", DAY, DAY.plusHours(1)).size());
        JsonNode day = values("constantDay", DAY, DAY.plusDays(1));
        assertEquals(1, day.size());
        assertTrue(noValue(day.get(0)));
    }

    @Test
    void roleSiteTenantAndModuleGuardsRemainIndependent() {
        long id = create("net", "{demoImport}", "hour", "SUM");
        expect(HttpMethod.GET, "/api/computed-points?siteId=" + site, null, readerToken, 200);
        expect(HttpMethod.POST, "/api/computed-points", point("other", "1", "hour", "SUM"), readerToken, 403);
        expect(HttpMethod.GET, "/api/computed-points?siteId=" + site, null, unboundToken, 403);
        expect(HttpMethod.PUT, "/api/computed-points/" + id, point("net", "1", "hour", "SUM"), foreignToken, 404);
        jdbcTemplate.update("UPDATE tenant_module SET enabled=0 WHERE tenant_id=? AND module_code='compute'", tenant);
        // 模块集合有 60s 进程内缓存（TenantModuleProviderImpl）：只改库，已缓存租户仍放行……
        expect(HttpMethod.GET, "/api/computed-points?siteId=" + site, null, adminToken, 200);
        // ……显式 invalidate 后才立即生效（运营停用走服务层会触发，此处直接改库需手动失效）。
        tenantModuleProvider.invalidate(tenant);
        expect(HttpMethod.GET, "/api/computed-points?siteId=" + site, null, adminToken, 403);
    }

    @Test
    void capstoneFormulaChangeRecomputesAtReadTimeAndSoftDeleteAllowsReuse() {
        frame(sn, "demoImport", "10", DAY);
        frame(sn, "demoExport", "2", DAY);
        refresh();
        long id = create("net", "{demoImport}-{demoExport}", "hour", "SUM");
        money("8", values("net", DAY, DAY.plusHours(1)).get(0).path("value"));
        Map<String,Object> change = point("net", "{demoImport}-2*{demoExport}", "hour", "SUM");
        expect(HttpMethod.PUT, "/api/computed-points/" + id, change, adminToken, 200);
        money("6", values("net", DAY, DAY.plusHours(1)).get(0).path("value"), "旧时间窗按新公式查询期重算，无版本快照");
        change.put("enabled", 0);
        expect(HttpMethod.PUT, "/api/computed-points/" + id, change, adminToken, 200);
        expect(HttpMethod.GET, valuePath("net", DAY, DAY.plusHours(1)), null, adminToken, 404);
        expect(HttpMethod.DELETE, "/api/computed-points/" + id, null, adminToken, 200);
        assertEquals(1, jdbcTemplate.queryForObject("SELECT deleted FROM computed_point WHERE id=?", Integer.class, id));
        assertNotEquals(id, create("net", "{demoImport}-{demoExport}", "hour", "SUM"));
        money("8", values("net", DAY, DAY.plusHours(1)).get(0).path("value"));
        // 注：虚拟点位不被计费/收益消费，仅由源码检索支持；billing 调度在本 IT 关闭，此处不做空断言冒充实证。
    }

    @Test
    void capstoneSourceGapBreaksHourAndDayThenRecoveryRestoresBoth() {
        seedDay();
        create("hourly", "{demoImport}-{demoExport}", "hour", "SUM");
        create("daily", "{demoImport}-{demoExport}", "day", "SUM");
        money("192", values("daily", DAY, DAY.plusDays(1)).get(0).path("value"));
        LocalDateTime gap = DAY.plusHours(5);
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn=? AND metric='demoExport' AND time>=? AND time<?",
                sn, Timestamp.valueOf(gap), Timestamp.valueOf(gap.plusHours(1)));
        assertEquals(0L, rawCount("demoExport", gap));
        assertEquals(1L, rawCount("demoImport", gap), "保留另一引用，union仍有该小时桶");
        refresh();
        assertEquals(0L, jdbcTemplate.queryForObject("SELECT count(*) FROM hourly_telemetry_agg WHERE device_sn=? AND metric='demoExport' AND bucket=?",
                Long.class, sn, Timestamp.valueOf(gap)));
        assertTrue(noValue(values("hourly", gap, gap.plusHours(1)).get(0)));
        assertTrue(noValue(values("daily", DAY, DAY.plusDays(1)).get(0)));
        frame(sn, "demoExport", "2", gap);
        refresh();
        money("8", values("hourly", gap, gap.plusHours(1)).get(0).path("value"));
        money("192", values("daily", DAY, DAY.plusDays(1)).get(0).path("value"));
    }

    @Test
    void bootMigratesDatabaseAndFeatureFlagsHaveDifferentBeanSemantics() {
        assertNotNull(flyway.info().current());
        assertEquals(0, flyway.info().pending().length);
        assertTrue(jdbcTemplate.queryForObject("SELECT count(*) FROM flyway_schema_history WHERE success", Long.class) > 0);
        for (String absent : List.of("mqttConfig", "telemetryBusConfig", "telemetrySimulator", "telemetryBusPublisher",
                "telemetryBusConsumer", "workOrderEventPublisher", "workOrderEventConsumer")) assertFalse(context.containsBean(absent), absent);
        assertTrue(context.containsBean("telemetryInboundHandler"), "MQTT关闭不等于所有接入辅助bean缺席");
        BillScheduleService bills = context.getBean(BillScheduleService.class);
        assertEquals(false, ReflectionTestUtils.getField(bills, "scheduleEnabled"), "billing是保留bean、方法内跳过");
    }

    @Test
    void wrongDatabasePreventsFlywaySliceStartupWithoutStoppingAnyService() {
        String missingDb = "it_missing_" + suffix;
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, FlywayAutoConfiguration.class))
                .withPropertyValues("spring.datasource.url=" + POSTGRES.getJdbcUrl("postgres", missingDb),
                        "spring.datasource.username=postgres", "spring.datasource.password=postgres",
                        "spring.datasource.driver-class-name=org.postgresql.Driver",
                        "spring.datasource.hikari.connection-timeout=250", "spring.datasource.hikari.initialization-fail-timeout=1",
                        "spring.flyway.connect-retries=0", "spring.flyway.enabled=true")
                .run(c -> {
                    assertNotNull(c.getStartupFailure(), "目标数据库不存在时不能完成迁移启动");
                    boolean flywayFailure = false, missingDatabase = false;
                    for (Throwable cause = c.getStartupFailure(); cause != null; cause = cause.getCause()) {
                        flywayFailure |= cause instanceof org.flywaydb.core.api.FlywayException;
                        missingDatabase |= cause instanceof SQLException sql && "3D000".equals(sql.getSQLState())
                                && String.valueOf(sql.getMessage()).contains(missingDb);
                    }
                    assertTrue(flywayFailure, "失败必须来自Flyway而非其他组件");
                    assertTrue(missingDatabase, "根因必须是此临时PG的随机不存在数据库");
                });
    }

    private Long newTenant() {
        Long t = jdbcTemplate.queryForObject("INSERT INTO sys_tenant(name) VALUES (?) RETURNING id", Long.class, "IT-FORMULA-" + UUID.randomUUID());
        tenants.add(t);
        jdbcTemplate.update("INSERT INTO tenant_module(tenant_id,module_code,module_name,enabled) VALUES (?,'compute','公式',1)", t);
        return t;
    }
    private Long newSite(Long t) {
        return jdbcTemplate.queryForObject("INSERT INTO site(tenant_id,name,type) VALUES (?,?,'factory') RETURNING id", Long.class, t, "IT-FORMULA-" + suffix);
    }
    private Long user(Long t, String prefix, Long s, boolean isAdmin) {
        Long u = jdbcTemplate.queryForObject("INSERT INTO sys_user(tenant_id,username,password,password_changed) VALUES (?,?,?,true) RETURNING id",
                Long.class, t, prefix + suffix, new BCryptPasswordEncoder().encode(PASS));
        if (isAdmin) {
            Long role = jdbcTemplate.queryForObject("INSERT INTO sys_role(tenant_id,code,name,scope) VALUES (?,'admin','IT-FORMULA','TENANT') RETURNING id", Long.class, t);
            jdbcTemplate.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (?,?)", u, role);
        }
        if (s != null) jdbcTemplate.update("INSERT INTO user_site(user_id,site_id) VALUES (?,?)", u, s);
        return u;
    }
    private void frame(String serial, String metric, String value, LocalDateTime time) {
        jdbcTemplate.update("INSERT INTO device_telemetry(time,device_sn,metric,value) VALUES (?,?,?,?)", Timestamp.valueOf(time), serial, metric, new BigDecimal(value));
    }
    private void refresh() { jdbcTemplate.execute("SELECT refresh_telemetry_aggs()"); }
    private void seedDay() {
        for (int h = 0; h < 24; h++) {
            frame(sn, "demoImport", "10", DAY.plusHours(h));
            frame(sn, "demoExport", "2", DAY.plusHours(h));
        }
        refresh();
    }
    private long rawCount(String metric, LocalDateTime hour) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM device_telemetry WHERE device_sn=? AND metric=? AND time>=? AND time<?",
                Long.class, sn, metric, Timestamp.valueOf(hour), Timestamp.valueOf(hour.plusHours(1)));
    }
    private long pointCount() { return jdbcTemplate.queryForObject("SELECT count(*) FROM computed_point WHERE tenant_id=?", Long.class, tenant); }
    private Map<String,Object> point(String code, String expression, String period, String aggregation) {
        Map<String,Object> p = new HashMap<>();
        p.put("siteId", site); p.put("code", code); p.put("name", code); p.put("expression", expression);
        p.put("period", period); p.put("aggregation", aggregation); p.put("unit", "demo"); p.put("enabled", 1);
        return p;
    }
    private long create(String code, String expr, String period, String aggregation) {
        return expect(HttpMethod.POST, "/api/computed-points", point(code, expr, period, aggregation), adminToken, 200).path("id").asLong();
    }
    /** 缺数桶：application.yml default-property-inclusion=non_null，null 的 value 字段不序列化，桶仍带 time。 */
    private static boolean noValue(JsonNode bucket) {
        return bucket.has("time") && (bucket.path("value").isMissingNode() || bucket.path("value").isNull());
    }
    private String valuePath(String code, LocalDateTime start, LocalDateTime end) {
        return "/api/computed-points/values?siteId=" + site + "&code=" + code + "&start=" + start + "&end=" + end;
    }
    private JsonNode values(String code, LocalDateTime start, LocalDateTime end) { return expect(HttpMethod.GET, valuePath(code,start,end), null, adminToken, 200); }
    private String login(String username) { return expect(HttpMethod.POST, "/api/auth/login", Map.of("username", username, "password", PASS), null, 200).path("token").asText(); }
    private static void money(String expected, JsonNode actual) { money(expected, actual, actual.toString()); }
    private static void money(String expected, JsonNode actual, String message) {
        assertTrue(actual.isNumber(), message);
        assertEquals(0, new BigDecimal(expected).compareTo(actual.decimalValue()), message);
    }
    private JsonNode expect(HttpMethod method, String path, Object body, String token, int status) {
        HttpHeaders headers = new HttpHeaders(); headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) headers.setBearerAuth(token);
        ResponseEntity<JsonNode> r = restTemplate.exchange(path, method, new HttpEntity<>(body, headers), JsonNode.class);
        assertEquals(status, r.getStatusCode().value(), path + ": " + r.getBody());
        assertNotNull(r.getBody());
        assertEquals(status == 200 ? 0 : status, r.getBody().path("code").asInt(), String.valueOf(r.getBody()));
        return r.getBody().path("data");
    }
}
