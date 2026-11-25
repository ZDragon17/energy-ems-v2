package com.energy.ocpp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * OCPP 事务状态机实体（表 ocpp_transaction，V91 + V92 新列）。
 */
@Data
@TableName("ocpp_transaction")
public class OcppTransaction {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 设备ID */
    private Long deviceId;

    /** 桩编号 */
    private String chargePointId;

    /** 枪口号 */
    private Integer connectorId;

    /** OCPP transactionId */
    private String transactionId;

    /** 授权 IdToken */
    private String idToken;

    /** Started / Updated / Ended */
    private String status;

    private LocalDateTime startedAt;

    private LocalDateTime endedAt;

    /** 起始累计电量读数（kWh） */
    private BigDecimal startKwh;

    /** 结束累计电量读数（kWh） */
    private BigDecimal endKwh;

    /** 本次会话电量（kWh） */
    private BigDecimal energyKwh;

    /** stoppedReason */
    private String stopReason;

    /** V92：桥接生成的 charge_session 主键；非空表示已入账（T04 写入） */
    private Long chargeSessionId;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
