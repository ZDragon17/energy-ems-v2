package com.energy.ocpp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 充电桩状态实体（表 ocpp_charge_point，V91）。
 */
@Data
@TableName("ocpp_charge_point")
public class OcppChargePoint {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 绑定的 device_instance.id */
    private Long deviceId;

    /** OCPP 逻辑桩编号（URL 路径变量） */
    private String chargePointId;

    /** BootNotification: chargingStation.vendorName */
    private String vendor;

    /** BootNotification: chargingStation.model */
    private String model;

    /** BootNotification: chargingStation.serialNumber */
    private String serialNumber;

    /** 固件版本，可由 FirmwareStatusNotification 刷新 */
    private String firmwareVersion;

    /** BootNotification 状态：Accepted / Pending / Rejected */
    private String bootStatus;

    /** 最近心跳时间 */
    private LocalDateTime heartbeatAt;

    /** 最近 Boot 时间 */
    private LocalDateTime lastBootAt;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
