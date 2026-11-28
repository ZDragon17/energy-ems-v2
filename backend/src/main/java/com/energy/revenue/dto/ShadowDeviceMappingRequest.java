package com.energy.revenue.dto;

import lombok.Data;

import java.time.LocalDate;

/**
 * 影子结算外部设备映射创建/更新请求。
 */
@Data
public class ShadowDeviceMappingRequest {

    /** 站点ID（必填，设备必须归属该站点） */
    private Long siteId;

    /** 平台设备ID（必填，未删除且归属站点） */
    private Long deviceId;

    /** 外部系统标识（必填） */
    private String sourceSystem;

    /** 外部系统设备编号（必填） */
    private String externalDeviceId;

    /** 外部系统设备序列号（可选） */
    private String externalSerial;

    /** 数据口径（必填，energy/demand/revenue/ocpp） */
    private String dataScope;

    /** 生效起始日期（可选） */
    private LocalDate effectiveFrom;

    /** 生效结束日期（可选） */
    private LocalDate effectiveTo;

    /** 备注（可选） */
    private String note;
}
