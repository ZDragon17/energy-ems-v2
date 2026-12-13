package com.energy.billing.service;

import com.energy.billing.config.BillingDemandProperties;
import com.energy.billing.config.BillingMeteringProperties;
import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;

@Service
@RequiredArgsConstructor
public class BillingMeterScope {

    private final JdbcTemplate jdbcTemplate;
    private final BillingMeteringProperties metering;
    private final BillingDemandProperties demand;
    private final ObjectMapper objectMapper;

    public Scope resolve(Long siteId) {
        List<RegisteredMeter> registered = jdbcTemplate.query("""
                SELECT di.sn, di.deleted = 0 AND pt.deleted = 0 AS active FROM device_instance di
                JOIN product_template pt ON pt.id = di.product_id
                JOIN site s ON s.id = di.site_id AND s.tenant_id = di.tenant_id
                WHERE s.id = ? AND s.deleted = 0 AND pt.category = 'meter'
                ORDER BY di.sn
                """, (rs, row) -> new RegisteredMeter(rs.getString("sn"), rs.getBoolean("active")), siteId);
        List<String> candidates = registered.stream().filter(RegisteredMeter::active).map(RegisteredMeter::sn).toList();
        List<String> demandMeters = demand.metersFor(siteId);
        String siteKey = String.valueOf(siteId);
        List<String> energyMeters = metering.getMetersBySite().get(siteKey);
        if (metering.getMetersBySite().containsKey(siteKey)) {
            if (energyMeters == null || energyMeters.isEmpty()) {
                throw new BusinessException(422, "站点 " + siteId + " 的电度计量范围不能为空");
            }
            validate(siteId, energyMeters, candidates);
        }
        if (!demandMeters.isEmpty()) {
            validate(siteId, demandMeters, candidates);
            if (energyMeters != null && !new HashSet<>(energyMeters).equals(new HashSet<>(demandMeters))) {
                throw new BusinessException(422, "站点 " + siteId + " 的电度与月需量进线表配置不一致");
            }
        }
        List<String> selected = energyMeters != null ? energyMeters : demandMeters;
        if (selected.isEmpty()) {
            if (candidates.size() > 1) {
                throw new BusinessException(422, "站点 " + siteId + " 有多块电表，请配置总表或互不重叠的进线表");
            }
            selected = candidates;
        }
        List<String> sorted = selected.stream().sorted().toList();
        // 复审 W4-02 复核回退：registered 含软删表是有意设计——换表站点的 NULL-scope 存量
        // 日单存在真实歧义（当年可能用已删的分表计费），BillingWalkthroughIT 断言 422 +
        // 逃生通道（恢复歧义表 → 日单重算 v2 → 出月单）为刻意语义，不可放宽
        return new Scope(sorted, candidates.size() == 1 && registered.size() == 1,
                objectMapper.valueToTree(sorted).toString());
    }

    private void validate(Long siteId, List<String> selected, List<String> candidates) {
        if (new HashSet<>(selected).size() != selected.size()) {
            throw new BusinessException(422, "进线表配置重复: 站点 " + siteId + " 含重复 SN");
        }
        List<String> invalid = selected.stream().filter(sn -> !candidates.contains(sn)).toList();
        if (!invalid.isEmpty()) {
            throw new BusinessException(422, "站点 " + siteId + " 的进线表不属于本站、已删除或非电表: " + invalid);
        }
    }

    public record Scope(List<String> meters, boolean legacyUnambiguous, String snapshot) {
    }

    private record RegisteredMeter(String sn, boolean active) {
    }
}
