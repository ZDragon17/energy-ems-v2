package com.energy.billing.engine;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 计费任务实体（billing_job 表）：幂等补算框架的执行记录。
 *
 * <p>幂等键 {@code job_id = {type}:{siteId}:{period}:{version}}——
 * 同站点同账期同版本重复触发只执行一次；费率变更补算走新 version。</p>
 */
@Data
@TableName("billing_job")
public class BillingJobRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 幂等键：{jobType}:{siteId}:{period}:{billVersion} */
    private String jobId;

    private Long tenantId;

    /** daily_bill / monthly_bill / daily_revenue */
    private String jobType;

    private Long siteId;

    /** 日期（yyyy-MM-dd）或月份（yyyy-MM） */
    private String period;

    /** 补算轮次：费率变更后重算 = 新轮次 */
    private Integer billVersion;

    /** pending / running / success / failed */
    private String status;

    /** 结果摘要（金额合计等，供审计） */
    private String resultSnippet;

    private String errorMsg;

    private Integer retryCount;

    /** 乐观锁：抢占 pending → running */
    private Integer lockVersion;

    private Long operatorId;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
