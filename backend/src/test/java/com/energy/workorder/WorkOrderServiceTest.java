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
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工单服务单测：状态机合法性、独立验收（处理人执行/管理员验收）、告警转单、留痕、租户守卫、SSE 推送。
 * TenantContext 以超管视角（visible=null）注入，站点守卫全通过；租户隔离单独用例覆盖。
 * 服务实例默认以管理员角色运行（isAdminActor 桩 true，纯 Mockito 无 sa-token 会话）；
 * 非管理员（处理人/旁观者）视角用 {@link #plainService()}。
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

    @Mock
    private com.energy.common.spi.VisibleSitesProvider visibleSitesProvider;

    private WorkOrderService service;

    /** 最近一次 insert 的工单（selectById(100) 桩返回它，模拟真实持久化） */
    private WorkOrder lastOrder;

    @BeforeEach
    void setUp() {
        lenient().when(outboxMapper.insertOutbox(anyLong(), anyLong(), anyLong(), any(), any(), anyBoolean()))
                .thenReturn(1);
        service = spy(new WorkOrderService(orderMapper, eventMapper, alertRecordMapper, realtimePushService,
                sysUserService, visibleSitesProvider, outboxMapper));
        // 纯 Mockito 环境无 sa-token 会话（TenantContextHolder 恒 false）：管理员视角显式桩定
        lenient().doReturn(true).when(service).isAdminActor();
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
        lenient().when(orderMapper.selectForUpdate(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0, Long.class);
            return Long.valueOf(100L).equals(id) ? lastOrder : null;
        });
        // 条件更新（WHERE status=期望）：默认成功；并发冲突用例单独置 0
        lenient().when(orderMapper.update(any(), any())).thenReturn(1);
        // 派单/建单指定处理人：存在且同租户
        lenient().when(sysUserService.getById(anyLong())).thenAnswer(inv -> {
            com.energy.system.entity.SysUser u = new com.energy.system.entity.SysUser();
            u.setId(inv.getArgument(0, Long.class));
            u.setTenantId(1L);
            return u;
        });
        // 验收关闭读末次 resolve 事件：默认由其他用户（id=5）处理完成
        lenient().when(eventMapper.selectList(any())).thenReturn(List.of(resolveEvent(100L, 5L)));
        // 派单站点可见性：默认 null（超管口径，全站可见）；越权派单用例单独改桩
        lenient().when(visibleSitesProvider.visibleSiteIds(anyLong())).thenReturn(null);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    /** 非管理员视角服务（处理人/旁观者；TenantContextHolder.isAdmin 恒 false 即所见即所得）。 */
    private WorkOrderService plainService() {
        return new WorkOrderService(orderMapper, eventMapper, alertRecordMapper, realtimePushService,
                sysUserService, visibleSitesProvider, outboxMapper);
    }

    private static WorkOrderEvent resolveEvent(long orderId, long operatorId) {
        WorkOrderEvent e = new WorkOrderEvent();
        e.setOrderId(orderId);
        e.setAction("resolve");
        e.setFromStatus(WorkOrder.PROCESSING);
        e.setToStatus(WorkOrder.RESOLVED);
        e.setOperatorId(operatorId);
        e.setNote("现场处理完成");
        return e;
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

    /** 已恢复告警：遥测值回落口径（reason=value、恢复时间不早于触发时间） */
    private static AlertRecord valueRecoveredAlert(long id, long tenantId, long siteId) {
        AlertRecord a = alert(id, tenantId, siteId);
        a.setStatus("recovered");
        a.setOccurTime(java.time.LocalDateTime.now().minusMinutes(10));
        a.setRecoverTime(java.time.LocalDateTime.now().minusMinutes(1));
        a.setRecoverReason("value");
        return a;
    }

    @Test
    @DisplayName("获指派的管理员执行，另一管理员验收，每步留痕并推 SSE")
    void fullLegalTransitions() {
        WorkOrder order = service.create(SITE, "更换风机", "异响", "high", 99L, null);
        assertEquals(WorkOrder.OPEN, order.getStatus());

        assertEquals(WorkOrder.PROCESSING, service.transition(order.getId(), "start", null).getStatus());
        assertEquals(WorkOrder.RESOLVED, service.transition(order.getId(), "resolve", "已更换风机").getStatus());
        when(eventMapper.selectList(any())).thenReturn(List.of(resolveEvent(100L, 99L)));
        TenantContext.setUserId(5L);
        assertEquals(WorkOrder.CLOSED,
                service.transition(order.getId(), "close", "复验通过").getStatus());

        verify(eventMapper, times(4)).insert(any(WorkOrderEvent.class));
        verify(realtimePushService, times(4)).workOrderChanged(eq(1L), eq(SITE), eq(100L), any(), any());
    }

    @Test
    @DisplayName("指派处理人可自行 start/resolve（独立验收执行侧）；处理说明必填")
    void assignedOperatorFlow() {
        WorkOrderService operatorSvc = plainService();
        WorkOrder order = operatorSvc.create(SITE, "带处理人工单", null, null, 99L, null);
        assertEquals(WorkOrder.PROCESSING, operatorSvc.transition(order.getId(), "start", null).getStatus());
        assertEquals(WorkOrder.RESOLVED, operatorSvc.transition(order.getId(), "resolve", "已消缺").getStatus());
    }

    @Test
    @DisplayName("非处理人不可流转：未指派/指派给他人均 403；管理员专属动作 403")
    void nonOperatorForbidden() {
        WorkOrderService strangerSvc = plainService();
        WorkOrder unassigned = strangerSvc.create(SITE, "未指派单", null, null, null, null);
        assertEquals(403, assertThrows(BusinessException.class,
                () -> strangerSvc.transition(unassigned.getId(), "start", null)).getCode());

        WorkOrder others = strangerSvc.create(SITE, "派给他人", null, null, 88L, null);
        others.setStatus(WorkOrder.PROCESSING);
        assertEquals(403, assertThrows(BusinessException.class,
                () -> strangerSvc.transition(others.getId(), "resolve", "不是当前处理人")).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> service.transition(others.getId(), "resolve", "管理员也须获指派")).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> strangerSvc.transition(others.getId(), "cancel", "越权取消")).getCode());
    }

    @Test
    @DisplayName("处理人不可执行管理员专属动作，且仅 open 工单允许 start")
    void operatorCannotRunAdminActions() {
        WorkOrderService operatorSvc = plainService();
        WorkOrder order = operatorSvc.create(SITE, "带处理人工单2", null, null, 99L, null);
        operatorSvc.transition(order.getId(), "start", null);
        operatorSvc.transition(order.getId(), "resolve", "自检通过");
        assertEquals(403, assertThrows(BusinessException.class,
                () -> operatorSvc.transition(order.getId(), "close", "自行验收不被允许")).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> operatorSvc.transition(order.getId(), "reopen", "越权重开")).getCode());
        assertEquals(403, assertThrows(BusinessException.class,
                () -> operatorSvc.transition(order.getId(), "cancel", "越权取消")).getCode());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> operatorSvc.transition(order.getId(), "start", null)).getCode());
        assertEquals(WorkOrder.RESOLVED, order.getStatus());
        verify(orderMapper, times(2)).update(any(), any());
    }

    @Test
    @DisplayName("处理人流转的条件更新锁定 assignee_id=自己（并发改派后提交落空，复审要求）")
    void operatorTransitionCasLocksAssignee() {
        WorkOrderService operatorSvc = plainService();
        WorkOrder order = operatorSvc.create(SITE, "竞态防护", null, null, 99L, null);
        operatorSvc.transition(order.getId(), "start", null);
        service.transition(order.getId(), "resolve", "获指派的管理员提交结果");

        @SuppressWarnings({"unchecked", "rawtypes"})
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class);
        verify(orderMapper, times(2)).update(any(), captor.capture());
        assertTrue(captor.getAllValues().stream()
                        .allMatch(w -> w.getSqlSegment().contains("assignee_id")),
                "开工和提交处理结果都须限定 assignee_id，管理员也不例外");
    }

    @Test
    @DisplayName("验收关闭：说明必填、验收人≠最终处理人、关联告警须同租户同站点且遥测核验恢复")
    void acceptanceCloseGuards() {
        when(alertRecordMapper.selectById(11L)).thenReturn(alert(11L, 1L, SITE));
        WorkOrder order = service.createFromAlert(11L, "带告警工单", null);
        service.assign(order.getId(), 5L);
        TenantContext.setUserId(5L);
        WorkOrderService operatorSvc = plainService();
        operatorSvc.transition(order.getId(), "start", null);
        operatorSvc.transition(order.getId(), "resolve", "现场处理完成");
        TenantContext.setUserId(99L);

        // 缺验收说明
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "close", " ")).getCode());
        // 验收人 = 最终处理人（同一用户自行验收）→ 拒绝
        when(eventMapper.selectList(any())).thenReturn(List.of(resolveEvent(100L, 99L)));
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "close", "验收说明")).getCode());
        // 不同验收人，但关联告警仍 active → 拒绝
        when(eventMapper.selectList(any())).thenReturn(List.of(resolveEvent(100L, 5L)));
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "close", "验收说明")).getCode());
        // 归属不符：他租户的"已恢复"告警不算数
        AlertRecord foreignTenant = alert(11L, 2L, SITE);
        foreignTenant.setStatus("recovered");
        when(alertRecordMapper.selectById(11L)).thenReturn(foreignTenant);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "close", "验收说明")).getCode());
        // 同租户但异站点的"已恢复"告警也不算数
        AlertRecord otherSite = alert(11L, 1L, 8L);
        otherSite.setStatus("recovered");
        when(alertRecordMapper.selectById(11L)).thenReturn(otherSite);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "close", "验收说明")).getCode());
        // 停报超时恢复：指标未证明回归，不算遥测核验（冻结门 m00359）
        AlertRecord timeoutRecovered = valueRecoveredAlert(11L, 1L, SITE);
        timeoutRecovered.setRecoverReason("timeout");
        when(alertRecordMapper.selectById(11L)).thenReturn(timeoutRecovered);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "close", "验收说明")).getCode());
        // 人工恢复同样不算遥测核验
        AlertRecord manualRecovered = valueRecoveredAlert(11L, 1L, SITE);
        manualRecovered.setRecoverReason("manual");
        when(alertRecordMapper.selectById(11L)).thenReturn(manualRecovered);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "close", "验收说明")).getCode());
        // 恢复时间早于触发时间（时钟倒挂/脏数据）不算数
        AlertRecord clockSkew = valueRecoveredAlert(11L, 1L, SITE);
        clockSkew.setRecoverTime(clockSkew.getOccurTime().minusMinutes(5));
        when(alertRecordMapper.selectById(11L)).thenReturn(clockSkew);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "close", "验收说明")).getCode());
        // 遥测核验恢复（reason=value 且恢复时间不早于触发）→ 可关闭
        when(alertRecordMapper.selectById(11L)).thenReturn(valueRecoveredAlert(11L, 1L, SITE));
        assertEquals(WorkOrder.CLOSED, service.transition(order.getId(), "close", "验收说明").getStatus());
    }

    @Test
    @DisplayName("取消关单与重开处理（管理员返工回路）：原因必填；取消映射 closed；重开回 processing")
    void cancelAndReopenLifecycle() {
        WorkOrder a = service.create(SITE, "误建单", null, null, null, null);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(a.getId(), "cancel", "  ")).getCode());
        assertEquals(WorkOrder.CLOSED, service.transition(a.getId(), "cancel", "重复建单，取消").getStatus());

        WorkOrder b = service.create(SITE, "返工回路", null, null, 99L, null);
        service.transition(b.getId(), "start", null);
        service.transition(b.getId(), "resolve", "初步处理");
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(b.getId(), "reopen", null)).getCode());
        assertEquals(WorkOrder.PROCESSING,
                service.transition(b.getId(), "reopen", "现场照片缺失，返工").getStatus());
        assertEquals(WorkOrder.RESOLVED, service.transition(b.getId(), "resolve", "补充完成").getStatus());
        assertEquals(WorkOrder.CLOSED, service.transition(b.getId(), "close", "复验通过").getStatus());
    }


    @Test
    @DisplayName("各状态只接受对应动作：resolved 不可取消，open 不可重开")
    void actionSpecificPreStateRejectsFallback() {
        WorkOrder a = service.create(SITE, "恢复后误取消", null, null, 99L, null);
        service.transition(a.getId(), "start", null);
        service.transition(a.getId(), "resolve", "处理完成");
        // resolved 目标集含 closed，cancel 曾借道漏过——动作级规则必须拦下
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(a.getId(), "cancel", "借道关闭")).getCode());

        WorkOrder b = service.create(SITE, "未开工想重开", null, null, null, null);
        // open 目标集含 processing，reopen 曾借道漏过——同样拦下
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(b.getId(), "reopen", "借道开工")).getCode());
    }

    @Test
    @DisplayName("派单站点可见性：处理人须可见工单站点（超管 null=全站放行；不可见 400）")
    void assigneeSiteVisibilityEnforced() {
        WorkOrder order = service.create(SITE, "派给可见者", null, null, 5L, null);
        assertEquals(WorkOrder.OPEN, order.getStatus());

        // 同租户但站点不可见的用户不可派单
        when(visibleSitesProvider.visibleSiteIds(6L)).thenReturn(List.of(8L));
        // 建单时直接指定处理人同样受站点可见性约束
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.create(SITE, "建单即指定", null, null, 6L, null)).getCode());
        WorkOrder other = service.create(SITE, "派给不可见者", null, null, null, null);
        assertEquals(400, assertThrows(BusinessException.class,
                () -> service.assign(other.getId(), 6L)).getCode());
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
    @DisplayName("非法迁移拒绝：open 不能直接 resolve；cancel 取代旧直接关闭；closed 为终态")
    void illegalTransitionsRejected() {
        WorkOrder order = service.create(SITE, "检查逆变器", null, "normal", 99L, null);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "resolve", "x")).getCode());

        service.transition(order.getId(), "cancel", "误建取消");
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "start", null)).getCode());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.transition(order.getId(), "cancel", "已取消不可再取消")).getCode());
    }

    @Test
    @DisplayName("action 缺失 400（复审 P1-3：原 switch(null) NPE 500）；条件更新未命中 409（并发防护）")
    void actionNullAndConcurrentConflict() {
        WorkOrder order = service.create(SITE, "巡检", null, null, 99L, null);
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
        WorkOrder order = service.create(SITE, "清理滤网", null, null, 99L, null);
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
        WorkOrder order = service.create(SITE, "巡检储能舱", null, null, null, null);
        assertEquals(WorkOrder.OPEN, service.assign(order.getId(), 5L).getStatus());
        TenantContext.setUserId(5L);
        plainService().transition(order.getId(), "start", null);
        TenantContext.setUserId(99L);
        assertEquals(WorkOrder.PROCESSING, service.assign(order.getId(), 6L).getStatus());
        TenantContext.setUserId(6L);
        plainService().transition(order.getId(), "resolve", "done");
        TenantContext.setUserId(99L);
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
                () -> service.transition(9L, "close", "验收说明")).getCode());
        verify(orderMapper, never()).updateById(any(WorkOrder.class));
    }

    @Test
    @DisplayName("列表：无 siteId 按可见站点 fail-closed（空集 IN(-1)）")
    void listFailClosedOnEmptyVisibleSites() {
        TenantContext.setVisibleSiteIds(java.util.Set.of());
        service.list(null, null, null);
        var captor = ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper.class);
        verify(orderMapper).selectList(captor.capture());
        var query = captor.getValue();
        assertTrue(query.getSqlSegment().contains("site_id IN"));
        assertTrue(query.getParamNameValuePairs().containsValue(-1L), "空可见站点集合须绑定不会匹配的站点 ID");
    }

    @Test
    @DisplayName("优先级白名单：非法值拒绝")
    void priorityWhitelist() {
        assertThrows(BusinessException.class, () -> service.create(SITE, "t", null, "asap", null, null));
        assertEquals("urgent", service.create(SITE, "t", null, "urgent", null, null).getPriority());
        assertEquals("normal", service.create(SITE, "t", null, null, null, null).getPriority());
    }
}
