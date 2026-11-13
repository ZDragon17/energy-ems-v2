package com.energy.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.billing.dto.ManualMeterRequest;
import com.energy.billing.entity.ManualMeter;
import com.energy.billing.mapper.ManualMeterMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;

/**
 * 手工抄表服务。
 */
@Service
@RequiredArgsConstructor
public class ManualMeterService {

    private final ManualMeterMapper manualMeterMapper;

    /**
     * 录入一条手工抄表。
     *
     * @param req 请求
     * @return 保存后的记录
     */
    public ManualMeter create(ManualMeterRequest req) {
        if (req.getSiteId() == null || req.getRecordDate() == null || req.getKwh() == null) {
            throw new BusinessException("siteId / recordDate / kwh 不能为空");
        }
        // 负电量是录入错误（R130 实证：-3 被接受会污染账单/收益装配）；
        // 0 允许（停机日抄表读数持平合法），上限防御异常巨值
        if (req.getKwh().signum() < 0) {
            throw new BusinessException(400, "电量不能为负: " + req.getKwh());
        }
        if (req.getKwh().doubleValue() > 1_000_000) {
            throw new BusinessException(400, "电量异常巨值（>100 万 kWh），请核对录入: " + req.getKwh());
        }
        TenantContext.assertSiteVisible(req.getSiteId());
        ManualMeter m = new ManualMeter();
        m.setTenantId(currentTenantId());
        m.setSiteId(req.getSiteId());
        m.setRecordDate(req.getRecordDate());
        m.setKwh(req.getKwh());
        m.setRemark(req.getRemark());
        manualMeterMapper.insert(m);
        return m;
    }

    /**
     * 分页查询手工抄表记录。
     *
     * @param siteId 站点ID
     * @param start  起始日期
     * @param end    结束日期
     * @param page   页码
     * @param size   每页大小
     * @return 分页
     */
    public Page<ManualMeter> page(Long siteId, LocalDate start, LocalDate end, long page, long size) {
        TenantContext.assertSiteVisible(siteId);
        LambdaQueryWrapper<ManualMeter> q = new LambdaQueryWrapper<>();
        if (siteId != null) {
            q.eq(ManualMeter::getSiteId, siteId);
        } else {
            java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                q.in(ManualMeter::getSiteId, visible.isEmpty() ? java.util.Set.of(-1L) : visible);
            }
        }
        if (start != null) {
            q.ge(ManualMeter::getRecordDate, start);
        }
        if (end != null) {
            q.le(ManualMeter::getRecordDate, end);
        }
        q.orderByDesc(ManualMeter::getRecordDate);
        return manualMeterMapper.selectPage(new Page<>(page, size), q);
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
