package com.energy.workorder;

import com.energy.alert.entity.AlertRecord;
import com.energy.alert.event.AlertPersistedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 告警自动建单监听器：订阅 alert 模块的「告警已落库」事件，为带 {@code autoWorkOrder}
 * 的规则自动创建工单。
 *
 * <p>依赖方向：本类位于 workorder 包、依赖 alert 包（读 {@link AlertRecord}），
 * 与 {@code WorkOrderService.createFromAlert} 既有方向一致；alert 侧不再反向依赖
 * workorder，模块循环因此消除。</p>
 *
 * <p>事务语义由 {@code AlertPersistedEvent} 的同步发布 + {@code WorkOrderService.createForNewAlert}
 * 的 {@code Propagation.MANDATORY} 共同保证：事件在告警落库事务内发布，监听器同步执行，
 * 无事务时 MANDATORY 直接抛异常，告警与工单要么同时提交、要么同时回滚。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AlertAutoWorkOrderListener {

    private final WorkOrderService workOrderService;

    /**
     * 同步消费「告警已落库」事件并自动建单。
     *
     * @param event 告警已落库事件
     */
    @EventListener
    public void onAlertPersisted(AlertPersistedEvent event) {
        AlertRecord alert = event.alertRecord();
        workOrderService.createForNewAlert(alert);
    }
}
