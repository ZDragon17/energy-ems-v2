package com.energy.site.service.impl;

import com.energy.common.exception.BusinessException;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.site.mapper.SiteMapper;
import com.energy.site.mapper.UserSiteMapper;
import com.energy.system.mapper.SysRoleMapper;
import com.energy.system.mapper.SysUserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SiteServiceImpl#deleteSite} 删除侧关联收口单测（复审 P1-10）。
 *
 * <p>覆盖：无关联配置时放行删除；活跃业务配置（电价方案等）存在时 409 阻断
 * 且不删除；未关闭工单阻断、已关闭工单不阻断；阻断消息逐项列出关联数量。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SiteServiceDeleteGuardTest {

    private static final long SITE_ID = 42L;

    @Mock
    private SiteMapper siteMapper;

    @Mock
    private UserSiteMapper userSiteMapper;

    @Mock
    private SysUserMapper sysUserMapper;

    @Mock
    private SysRoleMapper sysRoleMapper;

    @Mock
    private DeviceInstanceMapper deviceInstanceMapper;

    @Mock
    private JdbcTemplate jdbcTemplate;

    private SiteServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new SiteServiceImpl(userSiteMapper, sysUserMapper, sysRoleMapper,
                deviceInstanceMapper, jdbcTemplate);
        ReflectionTestUtils.setField(service, "baseMapper", siteMapper);
        // 超管上下文：可见集合 null=不限站点
        com.energy.common.context.TenantContext.clear();
        // 设备为 0（设备阻断在 R112 已有独立校验，此处聚焦关联配置）
        when(deviceInstanceMapper.selectCount(any())).thenReturn(0L);
    }

    private void stubAllTablesZero() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(0L);
    }

    @Test
    @DisplayName("无任何关联配置：放行删除")
    void should_delete_when_noReferencedRows() {
        stubAllTablesZero();

        service.deleteSite(SITE_ID);

        verify(siteMapper).deleteById(SITE_ID);
    }

    @Test
    @DisplayName("电价方案等活跃配置存在：409 阻断且不删除")
    void should_block_when_activeConfigExists() {
        // 让 tariff_scheme 返回 2，其余 0
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenAnswer(inv -> {
                    String sql = inv.getArgument(0);
                    return sql.contains("tariff_scheme") ? 2L : 0L;
                });

        BusinessException ex = assertThrows(BusinessException.class, () -> service.deleteSite(SITE_ID));

        assertEquals(409, ex.getCode());
        assertTrue(ex.getMessage().contains("电价方案 2 条"), "消息应列出阻断项: " + ex.getMessage());
        verify(siteMapper, never()).deleteById(SITE_ID);
    }

    @Test
    @DisplayName("未关闭工单阻断、已关闭工单不阻断")
    void should_blockOpenWorkOrder_butAllowClosedOnly() {
        // open 工单 1 → 阻断
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenAnswer(inv -> {
                    String sql = inv.getArgument(0);
                    return sql.contains("work_order") ? 1L : 0L;
                });

        BusinessException ex = assertThrows(BusinessException.class, () -> service.deleteSite(SITE_ID));
        assertEquals(409, ex.getCode());
        assertTrue(ex.getMessage().contains("未关闭工单"), ex.getMessage());
        verify(siteMapper, never()).deleteById(SITE_ID);

        // 全部关闭 → 放行（work_order 计数走 status<>'closed' 条件，返回 0）
        stubAllTablesZero();
        service.deleteSite(SITE_ID);
        verify(siteMapper).deleteById(SITE_ID);
    }

    @Test
    @DisplayName("复审回归：阻断统计按活跃行口径——软删/历史行不计入")
    void should_countActiveRowsOnly_when_countingBlockers() {
        java.util.List<String> sqls = new java.util.ArrayList<>();
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenAnswer(inv -> {
                    sqls.add(inv.getArgument(0));
                    return 0L;
                });

        service.deleteSite(SITE_ID);

        verify(siteMapper).deleteById(SITE_ID);
        // 软删表必须带 deleted=0（否则软删过的配置永久阻断站点删除）
        assertTrue(sqls.stream().filter(x -> x.contains("tariff_scheme"))
                .allMatch(x -> x.contains("deleted = 0")), sqls.toString());
        assertTrue(sqls.stream().filter(x -> x.contains("one_line_diagram"))
                .allMatch(x -> x.contains("deleted = 0")), sqls.toString());
        // 充电定价只看启用行（改价保留的历史行不阻断）
        assertTrue(sqls.stream().filter(x -> x.contains("evcs_pricing"))
                .allMatch(x -> x.contains("enabled = 1") && x.contains("deleted = 0")), sqls.toString());
        // 调度策略只看 active（retired 版本不阻断）、签约只看 signed（terminated 不阻断）
        assertTrue(sqls.stream().filter(x -> x.contains("dispatch_strategy"))
                .allMatch(x -> x.contains("status = 'active'")), sqls.toString());
        assertTrue(sqls.stream().filter(x -> x.contains("vpp_signing"))
                .allMatch(x -> x.contains("status = 'signed'")), sqls.toString());
    }

    @Test
    @DisplayName("阻断消息逐项列出全部关联类型")
    void should_listAllBlockers_when_multipleReferences() {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class)))
                .thenAnswer(inv -> {
                    String sql = inv.getArgument(0);
                    if (sql.contains("tariff_scheme")) {
                        return 1L;
                    }
                    if (sql.contains("vpp_signing")) {
                        return 3L;
                    }
                    return 0L;
                });

        BusinessException ex = assertThrows(BusinessException.class, () -> service.deleteSite(SITE_ID));

        assertTrue(ex.getMessage().contains("电价方案 1 条"), ex.getMessage());
        assertTrue(ex.getMessage().contains("VPP 签约 3 条"), ex.getMessage());
    }
}
