package com.energy.vpp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * VPP 调度记录实体（vpp_dispatch）。
 */
@Data
@TableName("vpp_dispatch")
public class VppDispatch {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 签约ID */
    private Long signingId;

    /** 调度日期 */
    private LocalDate dispatchDate;

    /** 削减功率 kW */
    private BigDecimal reductionKw;

    /** 时长 h */
    private BigDecimal hours;

    /** 备注 */
    private String remark;

    /** 更正冲销标记：TRUE=已通过修订撤销（原行保留可追溯，不物理删除） */
    private Boolean voided;
}
