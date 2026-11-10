package com.energy.device.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 产品模板（物模型）实体，对应表 product_template。
 */
@Data
@TableName("product_template")
public class ProductTemplate {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 设备品类：pcs / inverter / meter / charger */
    private String category;

    /** 产品名称 */
    private String name;

    /** 厂商 */
    private String manufacturer;

    /** 型号 */
    private String model;

    /** 物模型 JSON（属性/功能/事件），原样存取（jsonb 列） */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String thingModelJson;

    /** 状态：1启用 0停用 */
    private Integer status;

    /** 逻辑删除：0未删除 1已删除 */
    @TableLogic
    private Integer deleted;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
