package com.energy.vpp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * VPP 签约实体（vpp_signing）。
 */
@Data
@TableName("vpp_signing")
public class VppSigning {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 可调容量 kW */
    private BigDecimal adjustableKw;

    /** 签约开始日期 */
    private LocalDate startDate;

    /** 签约结束日期 */
    private LocalDate endDate;

    /** 状态：signed / terminated */
    private String status;
}
