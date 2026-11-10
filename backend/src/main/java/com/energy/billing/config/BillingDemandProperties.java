package com.energy.billing.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 月需量正式结算配置（部署配置，不是 API/schema 契约）。
 *
 * <p>只有管理员逐站点显式配置、并确认这些进线表互不重叠时才允许正式月需量；
 * 默认空 = 该站点不出正式需量账（月单需量费按 0，不构成正式需量结算）。</p>
 */
@Component
@ConfigurationProperties(prefix = "energy.billing.demand")
@Data
public class BillingDemandProperties {

    /**
     * 站点正式月需量进线表：key=siteId，value=互不重叠的进线电表 SN 列表。
     * 默认空：不得自动把全部 category=meter 设备当进线。
     */
    private Map<String, List<String>> metersBySite = new HashMap<>();

    /** 站点功率(activePower)采样最大间隔秒：15 分钟窗口内相邻采样超过该值视为缺数 */
    private long maxSampleGapSeconds = 300;

    /**
     * 取站点已确认的进线表 SN 列表。
     *
     * @param siteId 站点ID
     * @return SN 列表；未配置返回空列表
     */
    public List<String> metersFor(Long siteId) {
        if (siteId == null) {
            return List.of();
        }
        List<String> sns = metersBySite.get(String.valueOf(siteId));
        return sns == null ? List.of() : sns;
    }
}
