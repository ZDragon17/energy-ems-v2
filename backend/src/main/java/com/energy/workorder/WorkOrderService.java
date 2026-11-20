package com.energy.workorder;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.realtime.RealtimePushService;
import com.energy.system.service.ISysUserService;
import com.energy.workorder.mapper.WorkOrderEventMapper;
import com.energy.workorder.mapper.WorkOrderMapper;
import com.energy.workorder.mapper.WorkOrderOutboxMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 运维工单服务：告警一键转单 / 手工建单 + 状态机流转 + 留痕 + SSE 推送。
 *
 * <p>状态机：open → processing → resolved → closed；open/processing 可直接 close（取消关单）。
 * 非法迁移与参数缺失一律 BusinessException（拒绝静默改状态——竞品工单的 status 可随意改属反面教材）。
 * 每次动作写 work_order_event（动作/前后状态/操作人/备注），并推 workorder.changed 事件。</p>
 *
 * <p><b>并发控制（异构复审 P1-4 修正）</b>：状态迁移用条件更新
 * {@code UPDATE ... WHERE id=? AND status=期望值}，影响行数 0 = 并发迁移冲突 → 409，
 * 杜绝"读-改-写全字段回写"把他人已提交的状态覆盖回去；assign 同样只 set 指派列。
 * 工单变更事件（总线/直连 SSE）统一注册到事务提交后发布（回滚不发幽灵事件，P1-3）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkOrderService {

    /** 合法状态迁移表：from → 允许的 to 集合 */
    private static final Map<String, Set<String>> TRANSITIONS = Map.of(
            WorkOrder.OPEN, Set.of(WorkOrder.PROCESSING, WorkOrder.CLOSED),
            WorkOrder.PROCESSING, Set.of(WorkOrder.RESOLVED, WorkOrder.CLOSED),
            WorkOrder.RESOLVED, Set.of(WorkOrder.CLOSED),
            WorkOrder.CLOSED, Set.of()
    );

    private static final Set<String> PRIORITIES = Set.of("urgent", "high", "normal", "low");

    private final WorkOrderMapper orderMapper;
    private final WorkOrderEventMapper eventMapper;
    private final AlertRecordMapper alertRecordMapper;
    private final RealtimePushService realtimePushService;
    /** 派单校验处理人存在性与同租户归属（跨模块经 Service 接口，不直读 sys_user 表） */
    private final ISysUserService sysUserService;
    private final WorkOrderOutboxMapper outboxMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${energy.bus.enabled:false}")
    private boolean busEnabled;

    /** 工单列表（站点/状态/处理人过滤；租户 + 站点守卫）。 */
    public List<WorkOrder> list(Long siteId, String status, Long assigneeId) {
        if (siteId != null) {
            TenantContext.assertSiteVisible(siteId);
        }
        LambdaQueryWrapper<WorkOrder> qw = new LambdaQueryWrapper<>();
        qw.eq(WorkOrder::getTenantId, currentTenantId());
        if (siteId != null) {
            qw.eq(WorkOrder::getSiteId, siteId);
        } else {
            // 无 siteId：按可见站点裁剪（fail-closed 同告警记录口径）
            Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                qw.in(WorkOrder::getSiteId, visible.isEmpty() ? Set.of(-1L) : visible);
            }
        }
        if (status != null && !status.isBlank()) {
            qw.eq(WorkOrder::getStatus, status);
        }
        if (assigneeId != null) {
            qw.eq(WorkOrder::getAssigneeId, assigneeId);
        }
        qw.orderByDesc(WorkOrder::getCreateTime);
        return orderMapper.selectList(qw);
    }

    /** 工单详情 + 流转留痕。 */
    public Map<String, Object> detail(Long id) {
        WorkOrder order = mustGetOwned(id);
        List<WorkOrderEvent> events = eventMapper.selectList(new LambdaQueryWrapper<WorkOrderEvent>()
                .eq(WorkOrderEvent::getOrderId, id)
                .orderByAsc(WorkOrderEvent::getCreateTime));
        return Map.of("order", order, "events", events);
    }

    /** 手工建单。 */
    @Transactional
    public WorkOrder create(Long siteId, String title, String description, String priority,
                            Long assigneeId, LocalDateTime deadline) {
        return doCreate(siteId, title, description, priority, assigneeId, deadline, null);
    }

    /** 告警一键转单：标题缺省取告警摘要，来源与摘要进留痕（单条 create 事件，复审 P2-3）。 */
    @Transactional
    public WorkOrder createFromAlert(Long alertRecordId, String title, String priority) {
        AlertRecord alert = alertRecordMapper.selectById(alertRecordId);
        // 他租户告警按不存在处理（与 AlertRecordService.mustGet 同口径，不泄露存在性）
        if (alert == null || !java.util.Objects.equals(alert.getTenantId(), currentTenantId())) {
            throw new BusinessException(404, "告警记录不存在");
        }
        TenantContext.assertSiteVisible(alert.getSiteId());
        String finalTitle = cut(title == null || title.isBlank()
                ? "[告警] " + alert.getMessage()
                : title, 128);
        String desc = alert.getMetric() == null ? null
                : cut("来源告警 metric=" + alert.getMetric() + " value=" + alert.getValue(), 512);
        return doCreate(alert.getSiteId(), finalTitle, desc, priority, null, null, alertRecordId);
    }

    /** 建单内核：单条 INSERT + 单条 create 留痕 + 提交后 SSE。 */
    private WorkOrder doCreate(Long siteId, String title, String description, String priority,
                               Long assigneeId, LocalDateTime deadline, Long alertRecordId) {
        validateTitle(title);
        if (siteId == null) {
            throw new BusinessException(400, "站点不能为空");
        }
        TenantContext.assertSiteVisible(siteId);
        WorkOrder order = new WorkOrder();
        order.setTenantId(currentTenantId());
        order.setSiteId(siteId);
        order.setAlertRecordId(alertRecordId);
        order.setTitle(title);
        order.setDescription(cut(description, 512));
        order.setPriority(normalizePriority(priority));
        if (assigneeId != null) {
            validateAssignee(order.getTenantId(), assigneeId);
        }
        order.setAssigneeId(assigneeId);
        order.setDeadline(deadline);
        order.setStatus(WorkOrder.OPEN);
        order.setCreateBy(TenantContext.getUserId());
        orderMapper.insert(order);
        recordEvent(order, "create", null, WorkOrder.OPEN,
                alertRecordId == null ? "建单" : "转自告警#" + alertRecordId);
        pushAfterCommit(order, "create");
        return order;
    }

    /**
     * 状态流转：action ∈ start(开始处理) / resolve(处理完毕) / close(关闭)。
     * 条件更新保证并发安全：期望状态不匹配（他人已流转）→ 409。
     */
    @Transactional
    public WorkOrder transition(Long id, String action, String note) {
        if (action == null || action.isBlank()) {
            throw new BusinessException(400, "action 不能为空");
        }
        WorkOrder order = mustGetOwned(id);
        String from = order.getStatus();
        String to = switch (action) {
            case "start" -> WorkOrder.PROCESSING;
            case "resolve" -> WorkOrder.RESOLVED;
            case "close" -> WorkOrder.CLOSED;
            default -> throw new BusinessException(400, "未知动作: " + action);
        };
        Set<String> allowed = TRANSITIONS.getOrDefault(from, Set.of());
        if (!allowed.contains(to)) {
            throw new BusinessException(409, "工单状态 " + from + " 不允许 " + action + "（合法目标: " + allowed + "）");
        }
        if ("resolve".equals(action) && (note == null || note.isBlank())) {
            throw new BusinessException(409, "处理完毕须填写处理说明");
        }
        // 条件更新：仅当状态仍为 from 时生效（并发迁移丢失更新防护）
        LambdaUpdateWrapper<WorkOrder> uw = new LambdaUpdateWrapper<WorkOrder>()
                .eq(WorkOrder::getId, id)
                .eq(WorkOrder::getStatus, from)
                .set(WorkOrder::getStatus, to)
                .set(WorkOrder::getUpdateTime, LocalDateTime.now());
        if ("resolve".equals(action)) {
            uw.set(WorkOrder::getResolveNote, cut(note, 512));
        }
        if (WorkOrder.CLOSED.equals(to)) {
            uw.set(WorkOrder::getFinishTime, LocalDateTime.now());
        }
        int updated = orderMapper.update(null, uw);
        if (updated == 0) {
            throw new BusinessException(409, "工单状态已被他人变更，请刷新后重试");
        }
        order.setStatus(to);
        order.setUpdateTime(LocalDateTime.now());
        if ("resolve".equals(action)) {
            order.setResolveNote(cut(note, 512));
        }
        if (WorkOrder.CLOSED.equals(to)) {
            order.setFinishTime(LocalDateTime.now());
        }
        recordEvent(order, action, from, to, cut(note, 512));
        pushAfterCommit(order, action);
        return order;
    }

    /** 派单/改派（不改状态；open/processing 阶段可派；条件更新防并发覆盖状态）。 */
    @Transactional
    public WorkOrder assign(Long id, Long assigneeId) {
        WorkOrder order = mustGetOwned(id);
        if (WorkOrder.CLOSED.equals(order.getStatus()) || WorkOrder.RESOLVED.equals(order.getStatus())) {
            throw new BusinessException(409, "工单已" + ("closed".equals(order.getStatus()) ? "关闭" : "处理完毕") + "，不可派单");
        }
        if (assigneeId == null) {
            throw new BusinessException("处理人不能为空");
        }
        validateAssignee(order.getTenantId(), assigneeId);
        LambdaUpdateWrapper<WorkOrder> uw = new LambdaUpdateWrapper<WorkOrder>()
                .eq(WorkOrder::getId, id)
                .eq(WorkOrder::getStatus, order.getStatus())
                .set(WorkOrder::getAssigneeId, assigneeId)
                .set(WorkOrder::getUpdateTime, LocalDateTime.now());
        if (orderMapper.update(null, uw) == 0) {
            throw new BusinessException(409, "工单状态已被他人变更，请刷新后重试");
        }
        order.setAssigneeId(assigneeId);
        order.setUpdateTime(LocalDateTime.now());
        recordEvent(order, "assign", order.getStatus(), order.getStatus(), "派单#" + assigneeId);
        pushAfterCommit(order, "assign");
        return order;
    }

    /**
     * 关闭总线时在事务提交后本地推送 SSE。启用总线时由中继独立处理已提交的 outbox。
     */
    private void pushAfterCommit(WorkOrder order, String action) {
        if (busEnabled) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    doPush(order, action);
                }
            });
        } else {
            doPush(order, action);
        }
    }

    private void doPush(WorkOrder order, String action) {
        realtimePushService.workOrderChanged(order.getTenantId(), order.getSiteId(), order.getId(),
                order.getStatus(), action);
    }

    private void recordEvent(WorkOrder order, String action, String from, String to, String note) {
        WorkOrderEvent event = new WorkOrderEvent();
        event.setOrderId(order.getId());
        event.setAction(action);
        event.setFromStatus(from);
        event.setToStatus(to);
        event.setOperatorId(TenantContext.getUserId());
        event.setNote(cut(note, 512));
        event.setCreateTime(LocalDateTime.now());
        eventMapper.insert(event);
        // V77 outbox（v4.1 §1）：留痕与投递意图同事务原子——bus 关闭时 published_at
        // 直接置 now()（无需投递）；bus 开启时置 pending 由中继 at-least-once 投递
        try {
            // HashMap 而非 Map.of：siteId/tenantId 可为空（V77 site_id 允许 NULL，
            // 既有空租户兼容语义），Map.of 遇 null 会 NPE 回滚整个业务事务（门⑦复审 major）
            Map<String, Object> node = new HashMap<>();
            node.put("id", order.getId());
            node.put("tenantId", order.getTenantId());
            node.put("siteId", order.getSiteId());
            node.put("status", order.getStatus());
            node.put("action", action);
            int inserted = outboxMapper.insertOutbox(order.getId(), order.getTenantId(), order.getSiteId(),
                    action, objectMapper.writeValueAsString(node), !busEnabled);
            if (inserted != 1) {
                throw new BusinessException(500, "工单事件投递登记失败");
            }
        } catch (JsonProcessingException e) {
            log.error("event=workorder.outbox.serialize.failed orderId={}", order.getId(), e);
            throw new BusinessException(500, "工单事件投递登记失败");
        }
    }

    /** 创建时指定处理人与后续派单共用校验；保留既有空租户兼容语义。 */
    private void validateAssignee(Long tenantId, Long assigneeId) {
        var assignee = sysUserService.getById(assigneeId);
        boolean sameTenant = assignee != null && (tenantId == null || assignee.getTenantId() == null
                || tenantId.equals(assignee.getTenantId()));
        if (!sameTenant) {
            throw new BusinessException(400, "处理人不存在或非本租户用户: " + assigneeId);
        }
    }

    private void validateTitle(String title) {
        if (title == null || title.isBlank() || title.length() > 128) {
            throw new BusinessException("工单标题须为 1-128 字");
        }
    }

    private String normalizePriority(String priority) {
        String p = priority == null || priority.isBlank() ? "normal" : priority;
        if (!PRIORITIES.contains(p)) {
            throw new BusinessException("优先级仅支持 urgent/high/normal/low");
        }
        return p;
    }

    /** 截断到列长上限（转单标题/备注来自外部输入，超长截断而不是让整单失败） */
    private static String cut(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** 归属校验：他租户工单按 404 处理。 */
    private WorkOrder mustGetOwned(Long id) {
        WorkOrder order = orderMapper.selectById(id);
        if (order == null || !java.util.Objects.equals(order.getTenantId(), currentTenantId())) {
            throw new BusinessException(404, "工单不存在");
        }
        TenantContext.assertSiteVisible(order.getSiteId());
        return order;
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
