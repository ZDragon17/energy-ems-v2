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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
 * {@link SiteServiceImpl#deleteSite} 删除侧关联收口单测（复审 P1-10 + PF-08）。
 *
 * <p>覆盖：无关联配置时放行删除；活跃业务配置存在时 409 阻断且不删除；未关闭工单
 * 阻断、已关闭工单不阻断；阻断消息逐项列出关联数量；活跃行口径（deleted=0/enabled/
 * active/signed）以 SQL 文本断言锁定；9 项清点合并为单条 UNION ALL（PF-08）。</p>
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

    /** 表名 → {label, count}：mock 按 SQL 含表名返回对应行（单条 UNION 形态）。 */
    private final Map<String, Object[]> tableCounts = new HashMap<>();

    private void stubTableCount(String table, String label, long count) {
        tableCounts.put(table, new Object[]{label, count});
    }

    private void stubAllTablesZero() {
        tableCounts.clear();
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Map.Entry<String, Object[]> e : tableCounts.entrySet()) {
                if (sql.contains(e.getKey())) {
                    rows.add(Map.of("label", e.getValue()[0], "cnt", e.getValue()[1]));
                }
            }
            return rows;
        });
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
        // 注意顺序：stubAllTablesZero 会 clear 计数表（Answer 按调用时读取），先建桩再覆盖计数
        stubAllTablesZero();
        stubTableCount("tariff_scheme", "电价方案", 2);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.deleteSite(SITE_ID));

        assertEquals(409, ex.getCode());
        assertTrue(ex.getMessage().contains("电价方案 2 条"), "消息应列出阻断项: " + ex.getMessage());
        verify(siteMapper, never()).deleteById(SITE_ID);
    }

    @Test
    @DisplayName("未关闭工单阻断、已关闭工单不阻断")
    void should_blockOpenWorkOrder_butAllowClosedOnly() {
        stubAllTablesZero();
        stubTableCount("work_order", "未关闭工单", 1);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.deleteSite(SITE_ID));
        assertEquals(409, ex.getCode());
        assertTrue(ex.getMessage().contains("未关闭工单"), ex.getMessage());
        verify(siteMapper, never()).deleteById(SITE_ID);

        // 全部关闭 → 放行
        stubAllTablesZero();
        service.deleteSite(SITE_ID);
        verify(siteMapper).deleteById(SITE_ID);
    }

    @Test
    @DisplayName("阻断消息逐项列出全部关联类型")
    void should_listAllBlockers_when_multipleReferences() {
        stubAllTablesZero();
        stubTableCount("tariff_scheme", "电价方案", 1);
        stubTableCount("vpp_signing", "VPP 签约", 3);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.deleteSite(SITE_ID));

        assertTrue(ex.getMessage().contains("电价方案 1 条"), ex.getMessage());
        assertTrue(ex.getMessage().contains("VPP 签约 3 条"), ex.getMessage());
    }

    @Test
    @DisplayName("复审回归：活跃行口径以 SQL 文本锁定——软删/历史行不计入")
    void should_countActiveRowsOnly_when_countingBlockers() {
        List<String> sqls = new ArrayList<>();
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> {
            sqls.add(inv.getArgument(0));
            return List.of();
        });

        service.deleteSite(SITE_ID);

        verify(siteMapper).deleteById(SITE_ID);
        String sql = sqls.get(0);
        assertTrue(sql.contains("tariff_scheme") && sql.contains("deleted = 0"), sql);
        assertTrue(sql.contains("one_line_diagram") && sql.contains("deleted = 0"), sql);
        assertTrue(sql.contains("report_template") && sql.contains("deleted = 0"), sql);
        assertTrue(sql.contains("computed_point") && sql.contains("deleted = 0"), sql);
        assertTrue(sql.contains("evcs_pricing") && sql.contains("enabled = 1") && sql.contains("deleted = 0"), sql);
        assertTrue(sql.contains("dispatch_strategy") && sql.contains("status = 'active'"), sql);
        assertTrue(sql.contains("vpp_signing") && sql.contains("status = 'signed'"), sql);
        assertTrue(sql.contains("work_order") && sql.contains("status <> 'closed'"), sql);
        // PF-08：单条 UNION 合并（不再逐表 10 次 COUNT）
        assertEquals(1, sqls.size(), "关联清点应合并为单条 UNION ALL 查询");
    }
}
