package com.energy.alert.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 告警规则实体（alert_rule）。
 */
@Data
@TableName("alert_rule")
public class AlertRule {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID（可空，表示站点级规则） */
    private Long siteId;

    /** 设备ID（可空，表示设备级规则优先于站点级） */
    private Long deviceId;

    /** 指标名 */
    private String metric;

    /** 比较符：gt / lt / eq */
    private String op;

    /** 阈值 */
    private BigDecimal threshold;

    /** 级别：urgent / important / info */
    private String level;

    /** 消息模板，支持 {metric} {value} {threshold} 占位 */
    private String messageTpl;

    /** 是否启用：1 启用 / 0 停用 */
    private Integer enabled;
}
