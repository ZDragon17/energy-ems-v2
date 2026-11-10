package com.energy.alert.engine;

import com.energy.alert.lf.AlertContext;
import com.energy.alert.lf.AlertRuleNode;
import com.energy.common.context.TenantContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 基于责任链的告警评估器。
 *
 * <p>替代原 {@link AlertEvaluator} 的单体实现，把
 * ThresholdNode → DedupNode → NotifyNode 三个节点串成责任链：
 * 任一节点 {@link AlertRuleNode#shouldRun} 返回 false 即中断。</p>
 *
 * <p>标了 {@link Primary}，与原 {@link AlertEvaluator} 共存；原实现保留兼容。</p>
 */
@Slf4j
@Primary
@Service
@RequiredArgsConstructor
public class ChainAlertEvaluator {

    private final List<AlertRuleNode> nodes;

    /**
     * 评估一条遥测事件：构造上下文 → 按顺序跑责任链。
     *
     * <p>逐帧热路径，不加 {@code @Observed}（每帧一个 Observation + root span 开销过大）；
     * 耗时由 TelemetryBuffer 按冲刷批次计入 {@code energy.alert.evaluate.batch}。</p>
     *
     * @param event 遥测事件
     */
    public void evaluate(TelemetryEvent event) {
        if (event == null || event.metric() == null || event.value() == null) {
            return;
        }
        AlertContext ctx = new AlertContext();
        ctx.setSiteId(event.siteId());
        ctx.setDeviceId(event.deviceId());
        ctx.setMetric(event.metric());
        ctx.setValue(event.value());
        // 优先用设备所属租户：遥测在异步冲刷线程评估，没有请求级 TenantContext
        ctx.setTenantId(event.tenantId() != null ? event.tenantId() : currentTenantId());

        try {
            for (AlertRuleNode node : nodes) {
                if (!node.shouldRun(ctx)) {
                    log.debug("alert chain break at node={}, metric={}, value={}",
                            node.getClass().getSimpleName(), ctx.getMetric(), ctx.getValue());
                    break;
                }
                node.run(ctx);
            }
        } catch (Exception e) {
            log.error("alert chain evaluate failed, metric={}, value={}",
                    event.metric(), event.value(), e);
        }
    }

    /**
     * 当前租户ID，兜底 1L。
     *
     * @return 租户ID
     */
    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
