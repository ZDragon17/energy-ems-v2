package com.energy.alert.lf;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 告警责任链上下文。
 *
 * <p>在 ThresholdNode / DedupNode / NotifyNode 三个节点之间传递：
 * 入参由 {@code ChainAlertEvaluator} 填充，命中的 ruleId/level/message 由
 * ThresholdNode 回填，NotifyNode 读取后落 alert_record。</p>
 */
@Data
public class AlertContext {

    /** 站点ID */
    private Long siteId;

    /** 设备ID */
    private Long deviceId;

    /** 租户ID */
    private Long tenantId;

    /** 指标名 */
    private String metric;

    /** 触发值 */
    private BigDecimal value;

    /** 命中规则ID（ThresholdNode 回填） */
    private Long ruleId;

    /** 告警级别：urgent / important / info（ThresholdNode 回填） */
    private String level;

    /** 告警消息（ThresholdNode 回填） */
    private String message;

    private boolean autoWorkOrder;
}
