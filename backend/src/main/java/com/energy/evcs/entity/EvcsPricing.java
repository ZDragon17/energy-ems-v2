package com.energy.evcs.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 站点充电定价实体（evcs_pricing，V14 建表）。
 *
 * <p>每站点同一时刻只有一条 enabled=1 的当前价（部分唯一索引保证），改价=失效旧行+插入新行，
 * 历史行保留用于账期追溯。该表没有 deleted 列，全局 logic-delete-field 只对含该字段的实体生效，
 * 故此处无需也不应声明逻辑删除字段。</p>
 */
@Data
@TableName("evcs_pricing")
public class EvcsPricing implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 电费单价（元/kWh） */
    private BigDecimal energyPrice;

    /** 服务费单价（元/kWh） */
    private BigDecimal servicePrice;

    /** 生效日期 */
    private LocalDate effectiveDate;

    /** 是否当前生效：1 生效 / 0 已被新价取代 */
    private Integer enabled;

    /** 创建时间（交给库默认值，避免 JVM 与库时钟不一致） */
    @TableField(value = "create_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime createTime;

    /** 更新时间（失效旧行时由 SQL now() 写入） */
    @TableField(value = "update_time", insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime updateTime;
}
