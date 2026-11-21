package com.energy.integration;

import com.energy.system.entity.TenantModule;
import com.energy.system.mapper.TenantModuleMapper;
import com.energy.system.service.LicenseService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 积木授权 upsert 的 DB 级行为（复审 P2-4/P3-3，整体复核补测）：
 * 激活 upsert 冲突路径不抛异常；激活重放不缩短既有授权（更长保留/永久保留）；
 * 平台开通（grantRaw）为覆写语义（可主动缩短/清空）；吊销后可重新激活恢复。
 * 直接驱动 Mapper/Service，避开 HTTP 角色门（角色行为在单测+运行时冒烟覆盖）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class LicenseUpsertIT extends AbstractIT {

    /** 测试专属租户，避免污染演示租户 1 */
    private static final long TENANT = 9701L;

    @Autowired
    private TenantModuleMapper mapper;

    @Autowired
    private LicenseService licenseService;

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM tenant_module WHERE tenant_id = ?", TENANT);
    }

    private TenantModule row(String code) {
        return mapper.selectOne(new LambdaQueryWrapper<TenantModule>()
                .eq(TenantModule::getTenantId, TENANT)
                .eq(TenantModule::getModuleCode, code));
    }

    @Test
    @DisplayName("激活 upsert：新键插入；重放更早到期码不缩短长授权（GREATEST）")
    void upsertKeepsLongerExpiry() {
        LocalDateTime longExpiry = LocalDate.parse("2027-12-31").plusDays(1).atStartOfDay().minusSeconds(1);
        LocalDateTime shortExpiry = LocalDate.parse("2026-06-30").plusDays(1).atStartOfDay().minusSeconds(1);

        mapper.upsertGrant(TENANT, "reports", "报表中心", 100, longExpiry);
        assertEquals(longExpiry, row("reports").getExpiresAt());

        // 重放更早到期的激活码（同租户签名有效的场景）——长授权必须保留
        mapper.upsertGrant(TENANT, "reports", "报表中心", 100, shortExpiry);
        assertEquals(longExpiry, row("reports").getExpiresAt(), "重放短码不得缩短既有长授权");
    }

    @Test
    @DisplayName("激活 upsert：既有永久（NULL）授权不被短码缩短（CASE 判空）")
    void upsertKeepsPermanent() {
        mapper.upsertGrant(TENANT, "carbon", "能碳报表", 100, null);
        assertNull(row("carbon").getExpiresAt(), "永久授权");

        // 复审 SQL 初版 COALESCE 缺陷场景：永久行被短码激活后必须仍为永久
        LocalDateTime shortExpiry = LocalDate.parse("2026-06-30").plusDays(1).atStartOfDay().minusSeconds(1);
        mapper.upsertGrant(TENANT, "carbon", "能碳报表", 100, shortExpiry);
        assertNull(row("carbon").getExpiresAt(), "永久授权不得被短码激活改短");
    }

    @Test
    @DisplayName("平台开通 upsertGrantRaw：覆写语义——可主动缩短/清空为永久")
    void grantRawOverwrites() {
        LocalDateTime longExpiry = LocalDate.parse("2027-12-31").plusDays(1).atStartOfDay().minusSeconds(1);
        LocalDateTime shortExpiry = LocalDate.parse("2026-06-30").plusDays(1).atStartOfDay().minusSeconds(1);

        mapper.upsertGrantRaw(TENANT, "demand", "需量分析", longExpiry);
        assertEquals(longExpiry, row("demand").getExpiresAt());

        // 平台主动调整：缩短生效
        mapper.upsertGrantRaw(TENANT, "demand", "需量分析", shortExpiry);
        assertEquals(shortExpiry, row("demand").getExpiresAt(), "平台开通是覆写语义");

        // 清空到期日 = 永久开通
        mapper.upsertGrantRaw(TENANT, "demand", "需量分析", null);
        assertNull(row("demand").getExpiresAt());
    }

    @Test
    @DisplayName("吊销后重新激活：enabled 恢复 1，授权日按激活码")
    void revokeThenReactivate() throws Exception {
        String code = licenseService.generate(TENANT, List.of("storage"), LocalDate.now().plusYears(1));
        licenseService.activate(TENANT, code);
        assertTrue(row("storage").getEnabled() == 1);
        assertNotNull(row("storage").getExpiresAt());

        licenseService.revoke(TENANT, "storage");
        assertEquals(0, row("storage").getEnabled(), "吊销后 enabled=0");

        licenseService.activate(TENANT, code);
        assertEquals(1, row("storage").getEnabled(), "重新激活恢复");
    }
}
