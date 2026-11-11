package com.energy.billing.service;

import java.time.LocalDate;

/**
 * 分时电费计算服务端口。
 *
 * <p>实现同包内提供：{@code TelemetryTariffComputeServiceImpl}（@Primary，基于 device_telemetry
 * 时序数据聚合）与 {@code MockTariffComputeServiceImpl}（无数据环境兜底）。实现类放在 billing 包，
 * 避免 device 模块反向依赖 billing 形成包级循环（R178）。</p>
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
