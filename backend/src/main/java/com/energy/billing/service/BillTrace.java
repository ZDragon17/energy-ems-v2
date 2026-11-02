package com.energy.billing.service;

import com.energy.common.context.TenantContext;

/**
 * 日账单溯源上下文：由谁、经哪个计费任务、第几轮生成。
 *
 * @param jobId       计费任务幂等键；非任务触发（如月账单缺日补跑）为 null
 * @param billVersion 补算轮次
 * @param operatorId  触发人；定时任务为 null
 */
public record BillTrace(String jobId, int billVersion, Long operatorId) {

    /**
     * 非任务触发的直接生成（月账单缺日补跑等），轮次按 1 记。
     *
     * @return 溯源上下文
     */
    public static BillTrace direct() {
        return new BillTrace(null, 1, TenantContext.getUserId());
    }
}
