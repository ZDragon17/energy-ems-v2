package com.energy.tariff.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.dto.TariffSchemeRequest;
import com.energy.tariff.dto.TouPeriodRequest;
import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.entity.TariffTouPeriod;
import com.energy.tariff.mapper.TariffSchemeMapper;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 费率方案 CRUD 业务服务。
 */
@Service
@RequiredArgsConstructor
public class TariffSchemeService {

    private final TariffSchemeMapper schemeMapper;
    private final TariffTouPeriodMapper periodMapper;
    private final TariffQueryService tariffQueryService;

    /**
     * 按站点列出方案。
     *
     * @param siteId 站点ID
     * @return 列表
     */
    public List<TariffScheme> listBySite(Long siteId) {
        return schemeMapper.selectList(
                new LambdaQueryWrapper<TariffScheme>()
                        .eq(TariffScheme::getSiteId, siteId)
                        .orderByDesc(TariffScheme::getEffectiveDate));
    }

    /**
     * 按主键查。
     *
     * @param id 主键
     * @return 实体
     */
    public TariffScheme getById(Long id) {
        TariffScheme entity = schemeMapper.selectById(id);
        if (entity == null) {
            throw new BusinessException(404, "费率方案不存在: " + id);
        }
        return entity;
    }

    /**
     * 新建方案。
     *
     * @param req 请求
     * @return 实体
     */
    public TariffScheme create(TariffSchemeRequest req) {
        TariffScheme entity = new TariffScheme();
        BeanUtils.copyProperties(req, entity);
        schemeMapper.insert(entity);
        return entity;
    }

    /**
     * 更新方案。
     *
     * @param id  主键
     * @param req 请求
     * @return 实体
     */
    public TariffScheme update(Long id, TariffSchemeRequest req) {
        TariffScheme entity = getById(id);
        BeanUtils.copyProperties(req, entity);
        entity.setId(id);
        schemeMapper.updateById(entity);
        return entity;
    }

    /**
     * 删除方案（连同时段一并清理）。
     *
     * @param id 主键
     */
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long id) {
        getById(id);
        periodMapper.delete(new LambdaQueryWrapper<TariffTouPeriod>()
                .eq(TariffTouPeriod::getSchemeId, id));
        schemeMapper.deleteById(id);
    }

    /**
     * 列出方案下所有时段。
     *
     * @param schemeId 方案ID
     * @return 时段列表
     */
    public List<TariffTouPeriod> listPeriods(Long schemeId) {
        return periodMapper.selectList(
                new LambdaQueryWrapper<TariffTouPeriod>().eq(TariffTouPeriod::getSchemeId, schemeId));
    }

    /**
     * 新增时段。
     *
     * @param schemeId 方案ID
     * @param req      时段请求
     * @return 落库实体
     */
    public TariffTouPeriod addPeriod(Long schemeId, TouPeriodRequest req) {
        getById(schemeId);
        TariffTouPeriod p = new TariffTouPeriod();
        p.setSchemeId(schemeId);
        p.setPeriodType(req.getPeriodType());
        p.setStartTime(req.getStartTime());
        p.setEndTime(req.getEndTime());
        p.setPrice(req.getPrice());
        periodMapper.insert(p);
        return p;
    }

    /**
     * 删除时段。
     *
     * @param schemeId 方案ID
     * @param periodId 时段ID
     */
    public void deletePeriod(Long schemeId, Long periodId) {
        periodMapper.delete(new LambdaQueryWrapper<TariffTouPeriod>()
                .eq(TariffTouPeriod::getSchemeId, schemeId)
                .eq(TariffTouPeriod::getId, periodId));
    }

    /**
     * 返回站点当前生效方案（无则 404）。
     *
     * @param siteId 站点ID
     * @return 方案
     */
    public TariffScheme currentScheme(Long siteId) {
        TariffScheme scheme = tariffQueryService.findEffectiveScheme(siteId);
        if (scheme == null) {
            throw new BusinessException(404, "站点未配置生效费率方案: siteId=" + siteId);
        }
        return scheme;
    }
}
