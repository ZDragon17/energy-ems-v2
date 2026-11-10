package com.energy.billing.engine;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 费率版本快照实体（tariff_version_snapshot 表）。
 */
@Data
@TableName("tariff_version_snapshot")
public class TariffVersionSnapshot {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private Long schemeId;

    /** 站点内单调递增 */
    private Integer versionNo;

    /** 方案编码（冗余自方案名，供展示） */
    private String schemeCode;

    /** TOU/阶梯/需量完整序列化 JSON */
    private String snapshotJson;

    private LocalDate effectiveDate;

    private LocalDateTime createTime;
}
