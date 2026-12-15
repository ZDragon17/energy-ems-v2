package com.energy.alert.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 告警规则创建/更新请求。
 */
@Data
public class AlertRuleRequest {

    /** 站点ID */
    private Long siteId;

    /** 设备ID（可空） */
    private Long deviceId;

    /** 指标名 */
    private String metric;

    /** 比较符 gt/lt/eq */
    private String op;

    /** 阈值 */
    private BigDecimal threshold;

    /** 级别 urgent/important/info */
    private String level;

    /** 消息模板 */
    private String messageTpl;

    /** 名称（创建平台模板时必填；租户规则可空） */
    private String name;

    /** 是否启用 */
    private Integer enabled;

    private Boolean autoWorkOrder;
}
