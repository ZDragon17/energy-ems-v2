package com.energy.ocpp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 充电桩枪口状态实体（表 ocpp_connector，V91）。
 */
@Data
@TableName("ocpp_connector")
public class OcppConnector {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 桩编号 */
    private String chargePointId;

    /** 枪口号（OCPP connectorId，≥1） */
    private Integer connectorId;

    /** ConnectorStatusEnum：Available / Occupied / Reserved / Unavailable / Faulted */
    private String status;

    /** OCPP errorCode，默认 NoError */
    private String errorCode;

    /** 当前关联事务ID */
    private String currentTransactionId;

    private LocalDateTime updateTime;
}
