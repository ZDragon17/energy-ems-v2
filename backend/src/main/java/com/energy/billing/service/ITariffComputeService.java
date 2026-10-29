package com.energy.billing.service;

import java.time.LocalDate;

/**
 * 分时电费计算服务端口。
 *
 * <p>由 device 模块提供真实实现（基于 device_telemetry 时序数据聚合）；
 * billing 模块只依赖本接口，不 import device 实现类。</p>
 *
 * <p>当前 device 模块未就绪时，使用 billing 包内的默认 mock 实现。</p>
 */
public interface ITariffComputeService {

    /**
     * 计算某站点某日的分时电量与电费。
     *
     * @param siteId 站点ID
     * @param date   账单日期
     * @return 计算结果
     */
    TouComputeResult compute(Long siteId, LocalDate date);
}
