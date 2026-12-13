package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 总账分录（gl_entry，V97）。 */
@Data
@TableName("gl_entry")
public class GlEntry {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private String period;

    private String entryNo;

    /** 凭证内行号（从 1 起）：允许同科目同方向出现多行（V98 纠错） */
    private Integer lineNo;

    private LocalDate entryDate;

    private String sourceType;

    private String sourceId;

    private String description;

    private String accountCode;

    private String direction;

    private BigDecimal amount;

    private BigDecimal taxAmount;

    private String currency;

    private BigDecimal fxRate;

    private BigDecimal baseAmount;

    private Long reversalOf;

    private String status;

    private String algorithmVersion;

    private LocalDateTime createTime;
}
