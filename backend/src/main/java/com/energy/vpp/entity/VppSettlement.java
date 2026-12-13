package com.energy.vpp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.energy.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * VPP 结算实体（vpp_settlement）。
 */
@Data
@TableName(value = "vpp_settlement", autoResultMap = true)
public class VppSettlement {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 签约ID */
    private Long signingId;

    /** 结算周期 yyyy-MM */
    private String period;

    /** 容量补偿 */
    private BigDecimal capacityCompensation;

    /** 电量补偿 */
    private BigDecimal energyCompensation;

    /** 合计 */
    private BigDecimal total;

    /** 本次结算所用容量单价 元/kW·月（V18 落库；NULL=迁移前的历史结算） */
    private BigDecimal capacityPriceUsed;

    /** 本次结算所用电量单价 元/kWh（V18 落库；NULL=迁移前的历史结算） */
    private BigDecimal energyPriceUsed;

    /** 单价来源：signing=签约行级单价 / fallback=签约无单价回退旧固定价（V18 落库） */
    private String priceSource;

    /** 基线来源：reported=按调度填报值 / metered=按实测基线（V80 预留，当前恒 reported） */
    private String baselineSource;

    /** 同签约同周期版本号，从 1 起递增（V62） */
    private Integer billVersion;

    /** current=当前有效版本 / superseded=历史版本（V62，历史永久可查） */
    private String lifecycle;

    /** 本版本修订/替代的原结算ID（V62） */
    private Long reversedOf;

    /** 修订请求幂等键（客户端 UUID，非 NULL 唯一；V62；uuid 列需显式类型处理器） */
    @TableField(typeHandler = com.energy.common.mybatis.UuidTypeHandler.class)
    private UUID requestId;

    /** 输入快照：签约容量/有效区间/单价来源/参与调度ID与值/算法标识（jsonb；V62；NULL=迁移前历史单） */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String inputSnapshot;

    /** 修订输入 SHA-256（64 位小写 hex；V62） */
    private String inputFingerprint;

    /** 修订原因 1..255 字符（V62） */
    private String correctionReason;

    /** 版本创建时间（V62；NULL=迁移前历史单） */
    private LocalDateTime createdAt;

    /** 版本创建操作者ID（V62；NULL=迁移前历史单） */
    private Long operatorId;
}
