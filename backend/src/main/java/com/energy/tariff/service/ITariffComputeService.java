package com.energy.tariff.service;

import com.energy.tariff.engine.IntervalEnergy;
import com.energy.tariff.engine.TouBillResult;

import java.time.LocalDate;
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

    /**
     * 按账期日生效的分时电价方案计算电费。
     *
     * <p>历史账单/补算必须用本重载：LocalDate.now() 口径下，回溯生成往期账单
     * 会错用今天才生效的费率。默认实现回退旧签名（实时口径），费率实现类应覆盖。</p>
     *
     * @param siteId    站点ID
     * @param onDate    账期日（按 effective_date &le; onDate 选方案）
     * @param intervals 区间电量列表
     * @return 峰/平/谷电量与电度电费
     */
    default TouBillResult calculateTou(Long siteId, LocalDate onDate, List<IntervalEnergy> intervals) {
        return calculateTou(siteId, intervals);
    }
}
