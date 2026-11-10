package com.energy.device.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 设备实例实体，对应表 device_instance。
 */
@Data
@TableName("device_instance")
public class DeviceInstance {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 所属站点ID */
    private Long siteId;

    /** 产品模板ID */
    private Long productId;

    /** 设备序列号（全局唯一） */
    private String sn;

    /** 设备名称 */
    private String name;

    /** 通信协议：modbus / mqtt */
    private String protocol;

    /** 在线状态：online / offline / fault */
    private String status;

    /** 最近心跳时间 */
    private LocalDateTime lastHeartbeat;

    /** 逻辑删除：0未删除 1已删除 */
    @TableLogic
    private Integer deleted;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
