package com.energy.tariff.service;

import java.time.LocalDate;

/**
 * 费率快照读取 SPI：计算链优先消费不可变快照，保证费率变更不影响历史复算口径。
 *
 * <p>由持有快照存储的模块（billing）实现，tariff 模块只依赖本接口——
 * 方向 tariff ← billing 单向，不产生模块环。快照缺失时计算链回退活表。</p>
 */
public interface TariffSnapshotProvider {

    /**
     * 查账期日适用的费率快照视图。
     *
     * @param siteId 站点ID
     * @param onDate 账期日
     * @return 快照视图；无快照返回 null（调用方回退活表）
     */
    TariffSnapshotView findForDate(Long siteId, LocalDate onDate);
}
