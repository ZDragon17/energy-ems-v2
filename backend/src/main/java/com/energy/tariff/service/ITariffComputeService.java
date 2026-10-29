package com.energy.tariff.service;

import com.energy.tariff.engine.IntervalEnergy;
import com.energy.tariff.engine.TouBillResult;

import java.util.List;

/**
 * 费率计算对外接口：billing 等模块通过本接口调用，禁止跨模块直接读 tariff 表。
 */
public interface ITariffComputeService {

    /**
     * 按站点当前生效的分时电价方案计算电费。
     *
     * @param siteId    站点ID
     * @param intervals 区间电量列表
     * @return 峰/平/谷电量与电度电费
     */
    TouBillResult calculateTou(Long siteId, List<IntervalEnergy> intervals);
}
