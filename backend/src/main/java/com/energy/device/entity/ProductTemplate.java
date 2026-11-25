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

    /** 租户ID（平台共享目录行=1，R56 起服务层强制盖章） */
    private Long tenantId;

    /** 设备类型外键（device_type.id；V65 维度化） */
    private Long typeId;

    /** 设备品类 code 冗余：与 device_type.code 对应——解码管线/看板/AI 按 code 查询，零改动 */
    private String category;

    /** 产品名称 */
    private String name;

    /** 厂商外键（manufacturer.id；V65 维度化） */
    private Long manufacturerId;

    /** 厂商名冗余（与 manufacturer.name 对应，历史展示兼容） */
    private String manufacturer;

    /** 型号 */
    private String model;

    /** 物模型 JSON（属性/功能/事件），原样存取（jsonb 列） */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String thingModelJson;

    /** 派生来源产品模板ID（同类设备接入时从父模板继承物模型与点位映射） */
    private Long parentId;

    /** 派生来源的物模型版本号（锁定继承口径） */
    private Integer sourceVersionNo;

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
