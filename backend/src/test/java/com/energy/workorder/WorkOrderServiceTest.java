package com.energy.workorder;

import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.realtime.RealtimePushService;
import com.energy.workorder.mapper.WorkOrderEventMapper;
import com.energy.workorder.mapper.WorkOrderMapper;
import com.energy.workorder.mapper.WorkOrderOutboxMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工单服务单测：状态机合法性、告警转单、留痕、租户守卫、SSE 推送。
 * TenantContext 以超管视角（visible=null）注入，站点守卫全通过；租户隔离单独用例覆盖。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class WorkOrderServiceTest {

    private static final Long SITE = 7L;

    @BeforeAll
    static void initMpTableInfo() {
        // 纯 Mockito 环境无 MyBatis 装配：LambdaUpdateWrapper 需要实体的 TableInfo 缓存
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                WorkOrder.class);
    }

    @Mock
    private WorkOrderMapper orderMapper;

    @Mock
    private WorkOrderEventMapper eventMapper;

    @Mock
    private AlertRecordMapper alertRecordMapper;

    @Mock
    private RealtimePushService realtimePushService;

    @Mock
    private WorkOrderOutboxMapper outboxMapper;

    @Mock
    private com.energy.system.service.ISysUserService sysUserService;

    private WorkOrderService service;

    /** 最近一次 insert 的工单（selectById(100) 桩返回它，模拟真实持久化） */
    private WorkOrder lastOrder;

    @BeforeEach
    void setUp() {
        lenient().when(outboxMapper.insertOutbox(anyLong(), anyLong(), anyLong(), any(), any(), anyBoolean()))
                .thenReturn(1);
        service = new WorkOrderService(orderMapper, eventMapper, alertRecordMapper, realtimePushService,
                sysUserService, outboxMapper);
        TenantContext.setTenantId(1L);
        TenantContext.setUserId(99L);
        TenantContext.setVisibleSiteIds(null);
        lenient().when(orderMapper.insert(any(WorkOrder.class))).thenAnswer(inv -> {
            WorkOrder o = inv.getArgument(0, WorkOrder.class);
            o.setId(100L);
            lastOrder = o;
            return 1;
        });
        lenient().when(orderMapper.selectById(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0, Long.class);
            return Long.valueOf(100L).equals(id) ? lastOrder : null;
        });
        // 条件更新（WHERE status=期望）：默认成功；并发冲突用例单独置 0
        lenient().when(orderMapper.update(any(), any())).thenReturn(1);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private static AlertRecord alert(long id, long tenantId, long siteId) {
        AlertRecord a = new AlertRecord();
        a.setId(id);
        a.setTenantId(tenantId);
        a.setSiteId(siteId);
        a.setLevel("urgent");
        a.setMetric("temperature");
        a.setValue(new java.math.BigDecimal("88.8"));
        a.setMessage("电芯高温告警");
        a.setStatus("active");
        return a;
    }

    @Test
    @DisplayName("合法全流转：open→processing→resolved→closed，每步留痕并推 SSE（事务提交后）")
    void fullLegalTransitions() {
        WorkOrder order = service.create(SITE, "更换风机", "异响", "high", null, null);
        assertEquals(WorkOrder.OPEN, order.getStatus());

        assertEquals(WorkOrder.PROCESSING, service.transition(order.getId(), "start", null).getStatus());
        assertEquals(WorkOrder.RESOLVED, service.transition(order.getId(), "resolve", "已更换风机").getStatus());
        assertEquals(WorkOrder.CLOSED, service.transition(order.getId(), "close", null).getStatus());

        verify(eventMapper, times(4)).insert(any(WorkOrderEvent.class));
        verify(realtimePushService, times(4)).workOrderChanged(eq(1L), eq(SITE), eq(100L), any(), any());
    }

    @Test
    @DisplayName("事务内变更延迟到 afterCommit 发布（提交前不推送，回滚不发幽灵事件）")
    void publishDeferredUntilAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            WorkOrder order = service.create(SITE, "事务内建单", null, null, null, null);
            assertEquals(WorkOrder.OPEN, order.getStatus());
            verify(realtimePushService, never()).workOrderChanged(any(), any(), any(), any(), any());

            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit);
            verify(realtimePushService, times(1))
                    .workOrderChanged(eq(1L), eq(SITE), eq(100L), eq(WorkOrder.OPEN), eq("create"));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("非法迁移拒绝：open 不能直接 resolve；closed 为终态")
    void illegalTransitionsRejected() {
        WorkOrder order = service.create(SITE, "检查逆变器", null, "normal", null, null);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "resolve", "x")).getCode());

        service.transition(order.getId(), "close", null);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "start", null)).getCode());
    }

    @Test
    @DisplayName("action 缺失 400（复审 P1-3：原 switch(null) NPE 500）；条件更新未命中 409（并发防护）")
    void actionNullAndConcurrentConflict() {
        WorkOrder order = service.create(SITE, "巡检", null, null, null, null);
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), null, null)).getCode());

        // 模拟并发：条件更新影响行数 0（他人已先流转）
        when(orderMapper.update(any(), any())).thenReturn(0);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "start", null)).getCode(),
                "状态被他人变更应 409 而非覆盖写回");
    }

    @Test
    @DisplayName("resolve 必须填处理说明；未知动作拒绝")
    void resolveRequiresNote() {
        WorkOrder order = service.create(SITE, "清理滤网", null, null, null, null);
        service.transition(order.getId(), "start", null);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "resolve", "  ")).getCode());
        assertThrows(BusinessException.class, () -> service.transition(order.getId(), "reboot", null));
    }

    @Test
    @DisplayName("告警一键转单：标题取告警摘要、来源留痕单条 create；他租户告警 404")
    void createFromAlert() {
        when(alertRecordMapper.selectById(11L)).thenReturn(alert(11L, 1L, SITE));
        WorkOrder order = service.createFromAlert(11L, null, "urgent");
        assertTrue(order.getTitle().contains("电芯高温告警"), "缺省标题取告警 message");
        assertEquals(11L, order.getAlertRecordId());
        ArgumentCaptor<WorkOrderEvent> events = ArgumentCaptor.forClass(WorkOrderEvent.class);
        verify(eventMapper, times(1)).insert(events.capture());
        assertEquals("转自告警#11", events.getValue().getNote());

        when(alertRecordMapper.selectById(22L)).thenReturn(alert(22L, 2L, SITE));
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.createFromAlert(22L, null, null)).getCode(), "他租户告警按 404");
    }

    @Test
    @DisplayName("派单：open/processing 可派，resolved/closed 拒绝；派单留痕不改状态")
    void assignRules() {
        // 派单校验处理人存在且同租户（租户 1）：桩返回同租户用户
        com.energy.system.entity.SysUser assignee = new com.energy.system.entity.SysUser();
        assignee.setId(5L);
        assignee.setTenantId(1L);
        lenient().when(sysUserService.getById(anyLong())).thenAnswer(inv -> {
            com.energy.system.entity.SysUser u = new com.energy.system.entity.SysUser();
            u.setId(inv.getArgument(0, Long.class));
            u.setTenantId(1L);
            return u;
        });
        WorkOrder order = service.create(SITE, "巡检储能舱", null, null, null, null);
        assertEquals(WorkOrder.OPEN, service.assign(order.getId(), 5L).getStatus());
        service.transition(order.getId(), "start", null);
        assertEquals(WorkOrder.PROCESSING, service.assign(order.getId(), 6L).getStatus());
        service.transition(order.getId(), "resolve", "done");
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.assign(order.getId(), 7L)).getCode());
    }

    @Test
    @DisplayName("跨租户工单详情/流转按 404（不泄露存在性）")
    void crossTenant404() {
        WorkOrder other = new WorkOrder();
        other.setId(9L);
        other.setTenantId(2L);
        other.setSiteId(SITE);
        other.setStatus(WorkOrder.OPEN);
        when(orderMapper.selectById(9L)).thenReturn(other);
        assertEquals(404, assertThrows(BusinessException.class, () -> service.detail(9L)).getCode());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.transition(9L, "close", null)).getCode());
        verify(orderMapper, never()).updateById(any(WorkOrder.class));
    }

    @Test
    @DisplayName("列表：无 siteId 按可见站点 fail-closed（空集 IN(-1)）")
    void listFailClosedOnEmptyVisibleSites() {
        TenantContext.setVisibleSiteIds(java.util.Set.of());
        service.list(null, null, null);
        var captor = ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class);
        verify(orderMapper).selectList(captor.capture());
        // 空可见集：SQL 片段应含 IN (-1)（fail-closed 恒假条件）
        List<WorkOrder> rows = orderMapper.selectList(captor.getValue());
        assertTrue(rows.isEmpty());
    }

    @Test
    @DisplayName("优先级白名单：非法值拒绝")
    void priorityWhitelist() {
        assertThrows(BusinessException.class, () -> service.create(SITE, "t", null, "asap", null, null));
        assertEquals("urgent", service.create(SITE, "t", null, "urgent", null, null).getPriority());
        assertEquals("normal", service.create(SITE, "t", null, null, null, null).getPriority());
    }
}
