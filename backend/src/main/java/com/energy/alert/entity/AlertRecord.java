package com.energy.alert.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 告警记录实体（alert_record）。
 */
@Data
@TableName("alert_record")
public class AlertRecord {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 设备ID */
    private Long deviceId;

    /** 命中规则ID */
    private Long ruleId;

    /** 级别 */
    private String level;

    /** 指标 */
    private String metric;

    /** 触发值 */
    private BigDecimal value;

    /** 告警消息 */
    private String message;

    /** 状态：active / ack / recovered */
    private String status;

    /** 触发时间 */
    private LocalDateTime occurTime;

    /** 确认时间 */
    private LocalDateTime ackTime;

    /** 恢复时间 */
    private LocalDateTime recoverTime;

    /** 恢复原因（timeout/manual/value/dedup-merge），横向扩展批次 V74 新增 */
    private String recoverReason;
}
