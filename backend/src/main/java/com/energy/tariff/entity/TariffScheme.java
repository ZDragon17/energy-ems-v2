package com.energy.tariff.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 费率方案实体，对应表 tariff_scheme。
 */
@Data
@TableName("tariff_scheme")
public class TariffScheme {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 站点ID */
    private Long siteId;

    /** 方案名称 */
    private String name;

    /** 计费模式：tou / stepped / demand */
    private String mode;

    /** 生效日期 */
    private LocalDate effectiveDate;

    /** 1=平台电价模板（site_id 为空，仅平台侧维护）；0=站点方案（客户引用/自建） */
    private Integer isTemplate;

    /** 逻辑删除 */
    @TableLogic
    private Integer deleted;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 更新时间 */
    private LocalDateTime updateTime;
}
