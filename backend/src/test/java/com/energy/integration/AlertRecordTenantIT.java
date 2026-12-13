package com.energy.integration;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.alert.dto.AlertRecordVO;
import com.energy.alert.service.AlertRecordService;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 告警记录租户隔离：他租户记录不出现在列表、不可按 id 确认/恢复（按不存在 404 处理）。
 *
 * <p>回归：列表只按可见站点过滤、无租户条件（超管视角返回全部租户记录）；ack/recover 只做站点守卫，
 * 而 assertSiteVisible(null) 不设防——无站点的他租户记录可被任意登录用户按 id 确认。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AlertRecordTenantIT extends AbstractIT {

    @Autowired
    private AlertRecordService alertRecordService;

    private Long otherTenantRecordId;

    @BeforeEach
    void setUp() {
        // occur_time 置于未来：列表按发生时间倒序，若未被过滤必排第一页首位
        otherTenantRecordId = jdbcTemplate.queryForObject(
                "INSERT INTO alert_record (tenant_id, site_id, level, metric, value, message, status, occur_time) "
                        + "VALUES (2, NULL, 'info', 'tenantScope', 1, '他租户无站点告警', 'active', now() + interval '1 day') "
                        + "RETURNING id", Long.class);
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM alert_record WHERE metric = 'tenantScope'");
        TenantContext.clear();
    }

    @Test
    void otherTenantRecordHiddenEvenInSuperAdminView() {
        TenantContext.setTenantId(1L);
        TenantContext.setVisibleSiteIds(null); // 超管视角：不按站点裁剪
        Page<AlertRecordVO> page = alertRecordService.page(null, null, null, 1, 20);
        assertTrue(page.getRecords().stream().noneMatch(r -> otherTenantRecordId.equals(r.getId())),
                "他租户记录不应出现在本租户列表");
    }

    @Test
    void otherTenantRecordCannotBeAckedOrRecovered() {
        TenantContext.setTenantId(1L);
        TenantContext.setVisibleSiteIds(Set.of()); // 普通账号；无站点记录不受站点守卫约束
        BusinessException ack = assertThrows(BusinessException.class,
                () -> alertRecordService.ack(otherTenantRecordId));
        assertEquals(404, ack.getCode(), "他租户记录按不存在处理");
        assertThrows(BusinessException.class, () -> alertRecordService.recover(otherTenantRecordId));
        assertEquals("active", jdbcTemplate.queryForObject(
                "SELECT status FROM alert_record WHERE id = ?", String.class, otherTenantRecordId));
    }

    /**
     * tenant_id 列为 NOT NULL（V1 DDL），租户校验是唯一护栏时不存在 null 归属的记录；
     * 若未来迁移放宽该约束，此断言会失败并提示补服务端守卫。
     */
    @Test
    void tenantColumnStaysNotNull() {
        String nullable = jdbcTemplate.queryForObject(
                "SELECT is_nullable FROM information_schema.columns "
                        + "WHERE table_name = 'alert_record' AND column_name = 'tenant_id'", String.class);
        assertEquals("NO", nullable, "alert_record.tenant_id 须保持 NOT NULL（否则 mustGet 需把 null 归属按 404 处理）");
    }
}
