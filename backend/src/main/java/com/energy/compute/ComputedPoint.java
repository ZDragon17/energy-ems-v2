package com.energy.compute;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 虚拟点位（虚拟电表）：受限公式对站点遥测指标的派生计算（computed_point 表）。
 */
@Data
@TableName("computed_point")
public class ComputedPoint implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    /** 站点内唯一；表达式里用 {code} 引用原始遥测 metric */
    private String code;

    private String name;

    /** 受限公式（语法见 FormulaParser） */
    private String expression;

    private String unit;

    /** hour | day（day 仅支持 SUM 聚合） */
    private String period;

    /** SUM（电量类）| AVG（功率类，仅 hour 粒度） */
    private String aggregation;

    private Integer enabled;

    private Integer deleted;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
