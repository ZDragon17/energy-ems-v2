package com.energy.evcs.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.evcs.entity.EvcsPricing;
import com.energy.evcs.mapper.EvcsPricingMapper;
import com.energy.site.mapper.SiteMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 站点充电定价服务。
 *
 * <p>收益装配（TelemetryRevenueInputAssembler）按 site_id + enabled=1 读取单价，
 * 无配置行时充电收入按 0 计，所以必须有写入口。写入遵循表语义：
 * 每站点一条当前价，改价=失效旧行+插入新行，保留历史。</p>
 */
@Service
@RequiredArgsConstructor
public class EvcsPricingService {

    private final EvcsPricingMapper pricingMapper;
    private final SiteMapper siteMapper;

    /**
     * 查询站点当前生效定价。
     *
     * @param siteId 站点ID
     * @return 当前启用行；未配置返回 null
     */
    public EvcsPricing getActive(Long siteId) {
        return pricingMapper.selectOne(new LambdaQueryWrapper<EvcsPricing>()
                .eq(EvcsPricing::getSiteId, siteId)
                .eq(EvcsPricing::getEnabled, 1));
    }

    /**
     * 设置站点充电定价。
     *
     * <p>同事务内先失效旧行再插入新行，否则会违反"每站点仅一条启用行"的部分唯一索引；
     * 与现行价完全相同则直接返回，避免重复点保存让历史行无意义膨胀。</p>
     *
     * @param siteId       站点ID
     * @param energyPrice  电费单价（元/kWh）
     * @param servicePrice 服务费单价（元/kWh）
     * @return 生效中的定价行（同价重复提交时为原行）
     */
    @Transactional(rollbackFor = Exception.class)
    public EvcsPricing setPrice(Long siteId, BigDecimal energyPrice, BigDecimal servicePrice) {
        // 站点不存在时写入会产生孤儿行，收益装配永远读不到却占着唯一索引
        if (siteMapper.selectById(siteId) == null) {
            throw new BusinessException(404, "站点不存在");
        }
        EvcsPricing current = getActive(siteId);
        if (current != null
                && current.getEnergyPrice().compareTo(energyPrice) == 0
                && current.getServicePrice().compareTo(servicePrice) == 0) {
            return current;
        }
        if (current != null) {
            pricingMapper.update(null, new LambdaUpdateWrapper<EvcsPricing>()
                    .eq(EvcsPricing::getSiteId, siteId)
                    .eq(EvcsPricing::getEnabled, 1)
                    .set(EvcsPricing::getEnabled, 0)
                    .setSql("update_time = now()"));
        }
        EvcsPricing row = new EvcsPricing();
        row.setTenantId(currentTenantId());
        row.setSiteId(siteId);
        row.setEnergyPrice(energyPrice);
        row.setServicePrice(servicePrice);
        row.setEffectiveDate(LocalDate.now());
        row.setEnabled(1);
        try {
            pricingMapper.insert(row);
        } catch (DuplicateKeyException e) {
            // 并发改价时对方先插入了启用行，由部分唯一索引兜底；提示重试而不是 500
            throw new BusinessException(409, "该站点定价正在被其他人修改，请刷新后重试");
        }
        return row;
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
