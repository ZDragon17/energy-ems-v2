package com.energy.integration;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.energy.common.config.TenantRowFilterInterceptor;
import com.energy.common.context.TenantContext;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.site.entity.Site;
import com.energy.site.mapper.SiteMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 租户行级插件（第二道防线）：即使 service 层漏写租户条件，租户态也读写不到他租户行。
 * 直接走 Mapper、不经 service 过滤，才能证明是插件在拦。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TenantRowFilterIT extends AbstractIT {

    private static final long TENANT_B = 9700L;
    private static final long SITE_A = 9701L;
    private static final long SITE_B = 9702L;

    /** 有 tenant_id 列但不挂 MyBatis 实体的表（只经 JdbcTemplate/原生 SQL 访问），需在此显式登记，不得悄悄漏防。
     *  work_order_event_outbox（V77）：基础设施投递队列，中继经原生 SQL 读写（含 SKIP LOCKED），
     *  读写路径都在无租户上下文的调度/事务线程——不受租户插件过滤，租户隔离由写入侧携带的 tenant_id 保证可追溯。 */
    private static final Set<String> UNMAPPED_TENANT_TABLES = Set.of(
            "work_order_event_outbox",
            // SiteReadinessService scopes every signoff query and insert to the authorized site and tenant.
            "site_commissioning");

    @Autowired
    private SiteMapper siteMapper;
    @Autowired
    private ProductTemplateMapper productTemplateMapper;
    @Autowired
    private com.energy.system.mapper.SysRoleMapper sysRoleMapper;
    @Autowired
    private com.energy.system.mapper.TenantModuleMapper tenantModuleMapper;
    @Autowired
    private com.energy.vpp.mapper.VppSigningMapper vppSigningMapper;
    @Autowired
    private com.energy.alert.mapper.AlertRecordMapper alertRecordMapper;
    @Autowired
    private com.energy.device.mapper.DeviceInstanceMapper deviceInstanceMapper;
    @Autowired
    private com.energy.tariff.mapper.TariffTouPeriodMapper tariffTouPeriodMapper;

    @BeforeEach
    void setUp() {
        clean();
        jdbcTemplate.update("INSERT INTO sys_tenant (id, name, status, deleted) VALUES (?,'插件测试租户B',1,0)", TENANT_B);
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                + "VALUES (?,1,'插件A站','factory',1,0)", SITE_A);
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                + "VALUES (?,?,'插件B站','factory',1,0)", SITE_B, TENANT_B);
    }

    @AfterEach
    void clean() {
        TenantContext.clear();
        jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id = ?", TENANT_B);
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?,?) OR name = '插件新建站'", SITE_A, SITE_B);
        jdbcTemplate.update("DELETE FROM sys_tenant WHERE id = ?", TENANT_B);
    }

    private void asTenantUser(long tenantId) {
        TenantContext.setTenantId(tenantId);
        TenantContext.setUserId(900L);
        TenantContext.setCrossTenant(false);
    }

    @Test
    void tenantUserCannotReadOtherTenantRows() {
        asTenantUser(1L);
        assertNotNull(siteMapper.selectById(SITE_A));
        assertNull(siteMapper.selectById(SITE_B), "他租户行按 id 读也必须读不到");
        List<Site> all = siteMapper.selectList(Wrappers.<Site>lambdaQuery().in(Site::getId, SITE_A, SITE_B));
        assertEquals(List.of(SITE_A), all.stream().map(Site::getId).toList());
    }

    @Test
    void tenantUserCannotUpdateOrDeleteOtherTenantRows() {
        asTenantUser(1L);
        Site patch = new Site();
        patch.setId(SITE_B);
        patch.setName("被篡改");
        assertEquals(0, siteMapper.updateById(patch), "他租户行更新应命中 0 行");
        assertEquals(0, siteMapper.deleteById(SITE_B), "他租户行删除应命中 0 行");
        assertEquals("插件B站", jdbcTemplate.queryForObject(
                "SELECT name FROM site WHERE id = ?", String.class, SITE_B));
    }

    @Test
    void insertWithoutTenantIsStampedWithCurrentTenant() {
        asTenantUser(TENANT_B);
        Site s = new Site();
        s.setName("插件新建站");
        s.setType("factory");
        s.setStatus(1);
        s.setDeleted(0);
        siteMapper.insert(s);
        assertEquals(TENANT_B, jdbcTemplate.queryForObject(
                "SELECT tenant_id FROM site WHERE id = ?", Long.class, s.getId()),
                "漏设 tenantId 的新增行应被盖上当前租户章，而不是 NULL/他租户");
    }

    @Test
    void crossTenantAndNoContextBypass() {
        TenantContext.setTenantId(1L);
        TenantContext.setUserId(1L);
        TenantContext.setCrossTenant(true);
        assertNotNull(siteMapper.selectById(SITE_B), "平台超管可跨租户");
        TenantContext.clear();
        assertNotNull(siteMapper.selectById(SITE_B), "无上下文线程（调度/MQTT/匿名）不受影响");
    }

    @Test
    void loggedInUserWithoutTenantFailsClosed() {
        TenantContext.setUserId(900L);
        TenantContext.setCrossTenant(false);
        assertNull(siteMapper.selectById(SITE_A));
        assertNull(siteMapper.selectById(SITE_B));
    }

    @Test
    void sharedCatalogStaysVisibleToEveryTenant() {
        asTenantUser(TENANT_B);
        assertTrue(productTemplateMapper.selectCount(null) > 0, "平台共享产品目录不应被租户过滤隐藏");
    }

    /** 注解里的原生 SQL（JOIN / FOR UPDATE / ON CONFLICT / NOT EXISTS 子查询）租户态下必须能被 JSqlParser 改写。 */
    @Test
    void annotatedRawSqlSurvivesRewriteUnderTenantContext() {
        asTenantUser(TENANT_B);
        assertDoesNotThrow(() -> sysRoleMapper.selectRoleCodesByUserId(900L));
        assertDoesNotThrow(() -> tenantModuleMapper.selectByTenantId(TENANT_B));
        assertDoesNotThrow(() -> tenantModuleMapper.upsertGrantRaw(TENANT_B, "it-probe", "探针", null));
        assertDoesNotThrow(() -> tenantModuleMapper.upsertGrant(TENANT_B, "it-probe", "探针", 100, null));
        assertDoesNotThrow(() -> vppSigningMapper.selectForUpdate(-1L));
        assertDoesNotThrow(() -> alertRecordMapper.selectTimeoutActive());
        assertDoesNotThrow(() -> deviceInstanceMapper.refreshHeartbeat("NO-SUCH-SN", java.time.LocalDateTime.now()));
        Long schemeId = jdbcTemplate.query("SELECT max(id) FROM tariff_scheme",
                rs -> rs.next() ? (Long) rs.getObject(1) : null);
        if (schemeId != null) {
            assertDoesNotThrow(() -> tariffTouPeriodMapper.lockSchemeRow(schemeId));
        }
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM tenant_module WHERE tenant_id = ? AND module_code = 'it-probe'",
                Integer.class, TENANT_B), "upsert 显式 tenant_id 不应被插件改写成别的值");
    }

    @Test
    void everyTenantTableIsCoveredOrExplicitlyShared() {
        List<String> tablesWithTenantId = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.columns c WHERE table_schema = 'public' "
                        + "AND column_name = 'tenant_id' "
                        + "AND EXISTS (SELECT 1 FROM information_schema.tables t "
                        + "WHERE t.table_schema = 'public' AND t.table_name = c.table_name AND t.table_type = 'BASE TABLE')",
                String.class);
        Set<String> uncovered = new TreeSet<>();
        for (String table : tablesWithTenantId) {
            boolean covered = TenantRowFilterInterceptor.isTenantTable(table)
                    || TenantRowFilterInterceptor.SHARED_CATALOG.contains(table)
                    || UNMAPPED_TENANT_TABLES.contains(table);
            if (!covered) {
                uncovered.add(table);
            }
        }
        assertTrue(uncovered.isEmpty(),
                "含 tenant_id 的表既不受租户插件过滤、也未登记为共享目录/未映射表（新增租户表须二选一）: " + uncovered);
    }
}
