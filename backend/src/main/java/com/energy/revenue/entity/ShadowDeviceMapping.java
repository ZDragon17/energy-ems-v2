package com.energy.revenue.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 影子结算外部设备映射实体（shadow_device_mapping，V95）。
 *
 * <p>把外部计量/结算系统的设备编号映射到平台 {@code device_instance}，
 * 是影子结算对账证据归集的设备维度主数据。</p>
 */
@Data
@TableName("shadow_device_mapping")
public class ShadowDeviceMapping {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 平台设备ID（device_instance.id） */
    private Long deviceId;

    /** 外部系统标识（如 ems-vendor-a、grid-settlement） */
    private String sourceSystem;

    /** 外部系统设备编号 */
    private String externalDeviceId;

    /** 外部系统设备序列号（可选） */
    private String externalSerial;

    /** 数据口径：energy / demand / revenue / ocpp */
    private String dataScope;

    /** 状态：active 生效 / retired 停用 */
    private String status;

    /** 生效起始日期 */
    private LocalDate effectiveFrom;

    /** 生效结束日期 */
    private LocalDate effectiveTo;

    /** 备注 */
    private String note;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
