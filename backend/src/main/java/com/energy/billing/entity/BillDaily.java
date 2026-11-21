package com.energy.billing.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 日账单实体（bill_daily）。
 */
@Data
@TableName("bill_daily")
public class BillDaily {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 账单日期 */
    private LocalDate billDate;

    /** 总电量 kWh */
    private BigDecimal kwh;

    /** 峰段电量 kWh */
    private BigDecimal peakKwh;

    /** 平段电量 kWh */
    private BigDecimal flatKwh;

    /** 谷段电量 kWh */
    private BigDecimal valleyKwh;

    /** 电度电费（元） */
    private BigDecimal energyFee;

    /** 需量电费（元） */
    private BigDecimal demandFee;

    /** 总电费（元） */
    private BigDecimal totalFee;

    /** 冲正来源单ID（本单为冲正单时指向原单） */
    private Long reversedOf;

    /** 冲正原因 */
    private String reversalReason;

    /** 计费所用费率快照ID（V19 前生成的存量行为 null） */
    private Long snapshotId;
    /** 本单实际计费电表的 SN 列表（JSON 文本），存量日单可能为空。 */
    private String meterScope;

    /** 生成本单的计费任务幂等键（非任务触发为 null） */
    private String jobId;

    /** 补算轮次 */
    private Integer billVersion;

    /** active=当前有效；superseded=已被重算替代（保留供审计） */
    private String status;

    /** 触发人用户ID（定时任务为 null） */
    private Long generatedBy;

    /** 生成时间 */
    private LocalDateTime generatedAt;

    /** 当前有效账单状态值 */
    public static final String STATUS_ACTIVE = "active";

    /** 已被重算替代状态值 */
    public static final String STATUS_SUPERSEDED = "superseded";
}

