package com.energy.device.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 设备类型字典实体（平台共享目录），对应表 device_type。
 *
 * <p>product_template.category 冗余存储 {@link #code}——解码管线/看板/AI
 * 按 code 字符串查询产品，业务代码零改动；本表提供类型维度的独立维护面
 * （名称/描述/排序/启停），新增品类不再需要发版。</p>
 */
@Data
@TableName("device_type")
public class DeviceType {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 类型码（唯一）：pcs / inverter / meter / charger…，product_template.category 对应值 */
    private String code;

    /** 显示名 */
    private String name;

    /** 描述（业务定位说明） */
    private String description;

    /** 排序（向导/目录展示顺序） */
    private Integer sort;

    /** 1=启用 0=停用（停用后不可用于新产品，既有产品不受影响） */
    private Integer enabled;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
