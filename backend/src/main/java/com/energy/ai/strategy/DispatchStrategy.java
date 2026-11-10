package com.energy.ai.strategy;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 调度策略实体（dispatch_strategy 表）。
 */
@Data
@TableName("dispatch_strategy")
public class DispatchStrategy {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private String name;

    /** 站点内单调递增 */
    private Integer versionNo;

    /** rule / rl（预留） */
    private String strategyType;

    /** rule：时段/功率比；rl：模型引用 */
    private String paramsJson;

    /** draft / canary / active / retired */
    private String status;

    /** 灰度流量百分比（0-100） */
    private Integer canaryPct;

    private Long createdBy;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
