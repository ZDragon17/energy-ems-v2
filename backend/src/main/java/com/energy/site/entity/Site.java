package com.energy.site.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 站点实体（site）：数据隔离单元，type 为 factory/evcs/home。
 */
@Data
@TableName("site")
public class Site implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点名称 */
    private String name;

    /** 类型：factory / evcs / home */
    private String type;

    /** 地址 */
    private String address;

    /** 装机容量（kW） */
    private BigDecimal capacityKw;

    /** 变压器容量（kVA） */
    private BigDecimal transformerKva;

    /** 初始投资额（元，V14；空=未配置，投资回收分析按未配置提示） */
    private BigDecimal initialInvestment;

    /** 光伏装机容量（kW，V14；空=未配置，光伏预测拒绝计算） */
    private BigDecimal pvCapacityKw;

    /** 储能额定功率（kW，V14；空=未配置，调度建议拒绝计算） */
    private BigDecimal storagePowerKw;

    /** 状态：1启用 0停用 */
    private Integer status;

    /** 逻辑删除 */
    private Integer deleted;

    /** 创建时间 */
    @TableField(value = "create_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime createTime;

    /** 更新时间 */
    @TableField(value = "update_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime updateTime;
}
