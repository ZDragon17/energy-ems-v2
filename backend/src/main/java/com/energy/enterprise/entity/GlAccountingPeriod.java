package com.energy.enterprise.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 会计账期（gl_accounting_period，V97）。 */
@Data
@TableName("gl_accounting_period")
public class GlAccountingPeriod {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private String period;

    private String status;

    private Long nextEntrySeq;

    private LocalDateTime closeTime;

    private LocalDateTime postedTime;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
