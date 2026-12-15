package com.energy.workorder;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.context.TenantContextHolder;
import com.energy.common.exception.BusinessException;
import com.energy.common.realtime.RealtimePushService;
import com.energy.common.spi.VisibleSitesProvider;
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
import org.springframework.transaction.annotation.Propagation;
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
 * <p>状态机：open → processing → resolved → closed。动作与权限：
 * <ul>
 *   <li>start / resolve：仅<b>当前指派处理人</b>本人；</li>
 *   <li>close（验收关闭）：仅管理员，前置 = resolved + 必填验收说明 +
 *       验收人 ≠ 最终处理人（末次 resolve 事件操作者）+ 关联告警（如有）同租户同站点且经
 *       遥测核验恢复（recover_reason=value，停报超时/人工/合并不算）；</li>
 *   <li>cancel（取消关单）：仅管理员，前置 = open/processing + 必填原因（取代旧"直接关闭"）；</li>
 *   <li>reopen（重开处理）：仅管理员，resolved → processing + 必填原因（返工回路）。</li>
 * </ul>
 * 非法迁移、越权与参数缺失一律 BusinessException（拒绝静默改状态——竞品工单的 status 可随意改属反面教材）。
 * 每次动作写 work_order_event（动作/前后状态/操作人/备注），并推 workorder.changed 事件。</p>
 *
 * <p><b>并发控制（异构复审 P1-4 修正）</b>：状态迁移用条件更新
 * {@code UPDATE ... WHERE id=? AND status=期望值}，影响行数 0 = 并发迁移冲突 → 409，
 * 杜绝"读-改-写全字段回写"把他人已提交的状态覆盖回去；assign 同样只 set 指派列。
 * start/resolve 的 WHERE 同时限定 assignee_id=当前用户，并发被改派后条件更新落空 → 409，
 * 防止"派单换人后旧处理人的提交仍生效"。
 * 验收关闭需读取前置证据（最终处理人/告警状态），先 {@code SELECT ... FOR UPDATE} 行锁串行化
 * 证据校验窗口，再条件更新。工单变更事件（总线/直连 SSE）统一注册到事务提交后发布（回滚不发幽灵事件，P1-3）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkOrderService {

    /** 每个来源状态允许的动作。共享目标状态的动作仍须分别授权。 */
    private static final Map<String, Set<String>> ALLOWED_ACTIONS = Map.of(
            WorkOrder.OPEN, Set.of("start", "cancel"),
            WorkOrder.PROCESSING, Set.of("resolve", "cancel"),
            WorkOrder.RESOLVED, Set.of("close", "reopen"),
            WorkOrder.CLOSED, Set.of()
    );

    private static final Set<String> PRIORITIES = Set.of("urgent", "high", "normal", "low");

    private final WorkOrderMapper orderMapper;
    private final WorkOrderEventMapper eventMapper;
    private final AlertRecordMapper alertRecordMapper;
    private final RealtimePushService realtimePushService;
    /** 派单校验处理人存在性与同租户归属（跨模块经 Service 接口，不直读 sys_user 表） */
    private final ISysUserService sysUserService;
    /** 处理人可见站点（派单前置：管理员可见 ≠ 处理人可见；null=超管全站） */
    private final VisibleSitesProvider visibleSitesProvider;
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
        if (siteId == null) {
            throw new BusinessException(400, "站点不能为空");
        }
        TenantContext.assertSiteVisible(siteId);
        return doCreate(currentTenantId(), siteId, title, description, priority,
                assigneeId, deadline, null, TenantContext.getUserId());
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
        if (alert.getSiteId() == null) {
            throw new BusinessException(400, "告警未关联站点，无法转工单");
        }
        WorkOrder existing = orderMapper.selectOne(new LambdaQueryWrapper<WorkOrder>()
                .eq(WorkOrder::getTenantId, alert.getTenantId())
                .eq(WorkOrder::getSiteId, alert.getSiteId())
                .eq(WorkOrder::getAlertRecordId, alertRecordId)
                .isNull(WorkOrder::getCreateBy)
                .orderByAsc(WorkOrder::getId).last("LIMIT 1"));
        return existing != null ? existing : createForAlert(alert, title, priority, TenantContext.getUserId());
    }

    /** 仅由成功插入告警的事务调用，告警行和工单随同提交。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void createForNewAlert(AlertRecord alert) {
        String priority = switch (alert.getLevel()) {
            case "urgent" -> "urgent";
            case "important" -> "high";
            case null, default -> "normal";
        };
        createForAlert(alert, null, priority, null);
    }

    private WorkOrder createForAlert(AlertRecord alert, String title, String priority, Long operatorId) {
        String finalTitle = cut(title == null || title.isBlank()
                ? "[告警] " + alert.getMessage()
                : title, 128);
        String desc = alert.getMetric() == null ? null
                : cut("来源告警 metric=" + alert.getMetric() + " value=" + alert.getValue(), 512);
        return doCreate(alert.getTenantId(), alert.getSiteId(), finalTitle, desc, priority,
                null, null, alert.getId(), operatorId);
    }

    /** 建单内核：单条 INSERT + 单条 create 留痕 + 提交后 SSE。 */
    private WorkOrder doCreate(Long tenantId, Long siteId, String title, String description, String priority,
                               Long assigneeId, LocalDateTime deadline, Long alertRecordId, Long operatorId) {
        validateTitle(title);
        WorkOrder order = new WorkOrder();
        order.setTenantId(tenantId);
        order.setSiteId(siteId);
        order.setAlertRecordId(alertRecordId);
        order.setTitle(title);
        order.setDescription(cut(description, 512));
        order.setPriority(normalizePriority(priority));
        if (assigneeId != null) {
            validateAssignee(order.getTenantId(), siteId, assigneeId);
        }
        order.setAssigneeId(assigneeId);
        order.setDeadline(deadline);
        order.setStatus(WorkOrder.OPEN);
        order.setCreateBy(operatorId);
        orderMapper.insert(order);
        recordEvent(order, "create", null, WorkOrder.OPEN,
                alertRecordId == null ? "建单" : "转自告警#" + alertRecordId, operatorId);
        pushAfterCommit(order, "create");
        return order;
    }

    /**
     * 状态流转：action ∈ start(开始处理) / resolve(处理完毕，须说明) / close(验收关闭，管理员) /
     * cancel(取消关单，管理员，须原因) / reopen(重开处理，管理员，须原因)。
     * 权限：start/resolve 仅当前指派处理人，close/cancel/reopen 仅管理员。
     * 条件更新同时检查期望状态及执行侧指派身份，避免覆盖并发流转或改派。
     */
    @Transactional
    public WorkOrder transition(Long id, String action, String note) {
        if (action == null || action.isBlank()) {
            throw new BusinessException(400, "action 不能为空");
        }
        String to = switch (action) {
            case "start", "reopen" -> WorkOrder.PROCESSING;
            case "resolve" -> WorkOrder.RESOLVED;
            case "close", "cancel" -> WorkOrder.CLOSED;
            default -> throw new BusinessException(400, "未知动作: " + action);
        };
        WorkOrder order = mustGetOwned(id);
        boolean assigneeAction = "start".equals(action) || "resolve".equals(action);
        Long actorId = TenantContext.getUserId();
        if (assigneeAction) {
            if (actorId == null || !actorId.equals(order.getAssigneeId())) {
                throw new BusinessException(403, "仅工单当前指派处理人可执行该操作，请先派单");
            }
        } else if (!isAdminActor()) {
            throw new BusinessException(403, "仅管理员可执行该操作");
        }
        String from = order.getStatus();
        if (!ALLOWED_ACTIONS.getOrDefault(from, Set.of()).contains(action)) {
            throw new BusinessException(409, "工单状态 " + from + " 不允许 " + action);
        }
        if ("resolve".equals(action) && (note == null || note.isBlank())) {
            throw new BusinessException(409, "处理完毕须填写处理说明");
        }
        if ("close".equals(action) || "cancel".equals(action) || "reopen".equals(action)) {
            if (note == null || note.isBlank()) {
                throw new BusinessException(409, switch (action) {
                    case "close" -> "验收关闭须填写验收说明";
                    case "cancel" -> "取消关单须填写原因";
                    default -> "重开处理须填写原因";
                });
            }
        }
        if ("close".equals(action)) {
            // 验收关闭：行锁串行化证据校验窗口（并发 start/resolve/reopen 改前置证据会被串行化）
            order = mustGetOwnedForUpdate(id);
            from = order.getStatus();
            if (!WorkOrder.RESOLVED.equals(from)) {
                throw new BusinessException(409, "验收关闭仅限处理完毕（resolved）的工单");
            }
            assertCloseEvidence(order, id);
        }
        // 执行动作即使由管理员发起，也必须由同一指派人在预期状态下完成。
        LambdaUpdateWrapper<WorkOrder> uw = new LambdaUpdateWrapper<WorkOrder>()
                .eq(WorkOrder::getId, id)
                .eq(WorkOrder::getStatus, from)
                .set(WorkOrder::getStatus, to)
                .set(WorkOrder::getUpdateTime, LocalDateTime.now());
        if (assigneeAction) {
            uw.eq(WorkOrder::getAssigneeId, actorId);
        }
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
        recordEvent(order, action, from, to, cut(note, 512), TenantContext.getUserId());
        pushAfterCommit(order, action);
        return order;
    }

    /** 管理员判定（sa-token 会话角色，不信任客户端入参）；package-private 便于单元测试注入。 */
    boolean isAdminActor() {
        return TenantContextHolder.isSuperAdmin() || TenantContextHolder.isAdmin();
    }

    /**
     * 验收关闭前置证据：验收人须 ≠ 末次 resolve 事件操作者（最终处理人）；
     * 关联告警（如有）须同租户同站点且已 recovered，且恢复方式为遥测核验——
     * recover_reason='value'（指标值回落自动恢复）且恢复时间不早于触发时间。
     * timeout（停报超时）/ manual（人工）/ dedup-merge 不代表遥测已回归正常，不可充当验收证据
     * （冻结门 m00359：停报/合并不得描述为"遥测核验正常"）；此类工单走 reopen 返工或 cancel 取消。
     */
    private void assertCloseEvidence(WorkOrder order, Long id) {
        Long closerId = TenantContext.getUserId();
        List<WorkOrderEvent> lastResolve = eventMapper.selectList(new LambdaQueryWrapper<WorkOrderEvent>()
                .eq(WorkOrderEvent::getOrderId, id)
                .eq(WorkOrderEvent::getAction, "resolve")
                .orderByDesc(WorkOrderEvent::getId)
                .last("LIMIT 1"));
        if (lastResolve.isEmpty()
                || java.util.Objects.equals(lastResolve.get(0).getOperatorId(), closerId)) {
            throw new BusinessException(409, "验收人须不同于最终处理人");
        }
        if (order.getAlertRecordId() != null) {
            AlertRecord alert = alertRecordMapper.selectById(order.getAlertRecordId());
            boolean owned = alert != null
                    && java.util.Objects.equals(alert.getTenantId(), order.getTenantId())
                    && java.util.Objects.equals(alert.getSiteId(), order.getSiteId())
                    && "recovered".equals(alert.getStatus());
            if (!owned) {
                throw new BusinessException(409, "关联告警未恢复或归属不符，不可验收关闭");
            }
            boolean verified = "value".equals(alert.getRecoverReason())
                    && alert.getRecoverTime() != null
                    && (alert.getOccurTime() == null || !alert.getRecoverTime().isBefore(alert.getOccurTime()));
            if (!verified) {
                throw new BusinessException(409,
                        "关联告警非遥测核验恢复（停报超时/人工/合并不算），不可验收关闭。请重开返工，或重开后填写原因取消。");
            }
        }
    }

    /** 行锁读取 + 归属校验（验收关闭专用；锁行直到事务提交）。 */
    private WorkOrder mustGetOwnedForUpdate(Long id) {
        WorkOrder order = orderMapper.selectForUpdate(id);
        if (order == null || !java.util.Objects.equals(order.getTenantId(), currentTenantId())) {
            throw new BusinessException(404, "工单不存在");
        }
        TenantContext.assertSiteVisible(order.getSiteId());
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
        validateAssignee(order.getTenantId(), order.getSiteId(), assigneeId);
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
        recordEvent(order, "assign", order.getStatus(), order.getStatus(), "派单#" + assigneeId,
                TenantContext.getUserId());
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

    private void recordEvent(WorkOrder order, String action, String from, String to, String note, Long operatorId) {
        WorkOrderEvent event = new WorkOrderEvent();
        event.setOrderId(order.getId());
        event.setAction(action);
        event.setFromStatus(from);
        event.setToStatus(to);
        event.setOperatorId(operatorId);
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

    /**
     * 创建时指定处理人与后续派单共用校验；保留既有空租户兼容语义。
     * 同租户之外还须校验处理人<b>可见该站点</b>（VisibleSitesProvider，null=超管全站）：
     * 管理员能派单不代表处理人能到场——站点守卫在 mustGetOwned，不可见者接单即 403 死单（冻结门 m00312）。
     */
    private void validateAssignee(Long tenantId, Long siteId, Long assigneeId) {
        var assignee = sysUserService.getById(assigneeId);
        boolean sameTenant = assignee != null && (tenantId == null || assignee.getTenantId() == null
                || tenantId.equals(assignee.getTenantId()));
        if (!sameTenant) {
            throw new BusinessException(400, "处理人不存在或非本租户用户: " + assigneeId);
        }
        List<Long> visible = visibleSitesProvider.visibleSiteIds(assigneeId);
        if (siteId != null && visible != null && !visible.contains(siteId)) {
            throw new BusinessException(400, "处理人无该站点权限，不可派单: " + assigneeId);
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
