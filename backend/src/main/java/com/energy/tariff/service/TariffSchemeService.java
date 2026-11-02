package com.energy.tariff.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.dto.TariffDemandRequest;
import com.energy.tariff.dto.TariffSchemeRequest;
import com.energy.tariff.dto.TariffStepRequest;
import com.energy.tariff.dto.TouPeriodRequest;
import com.energy.tariff.entity.TariffDemand;
import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.entity.TariffStep;
import com.energy.tariff.entity.TariffTouPeriod;
import com.energy.tariff.mapper.TariffDemandMapper;
import com.energy.tariff.mapper.TariffSchemeMapper;
import com.energy.tariff.mapper.TariffStepMapper;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

/**
 * 费率方案 CRUD 业务服务。
 */
@Service
@RequiredArgsConstructor
public class TariffSchemeService {

    private final TariffSchemeMapper schemeMapper;
    private final TariffTouPeriodMapper periodMapper;
    private final TariffStepMapper stepMapper;
    private final TariffDemandMapper demandMapper;
    private final TariffQueryService tariffQueryService;
    private final org.springframework.beans.factory.ObjectProvider<TariffSnapshotProvider> snapshotProvider;

    /**
     * 已参与计费（有快照）的方案拒绝计费口径变更：改价只能新建方案并设生效日，
     * 否则复算历史账期会被新价格回溯。
     */
    private void assertPricingEditable(Long schemeId) {
        boolean snapshotted = snapshotProvider.stream().findFirst()
                .map(p -> p.isSnapshotted(schemeId)).orElse(false);
        if (snapshotted) {
            throw new BusinessException(409, "方案已参与计费，不可修改计费内容，请新建方案并设置生效日: " + schemeId);
        }
    }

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
        // 只改名称放行；站点/模式/生效日属计费口径
        boolean pricingChanged = !java.util.Objects.equals(req.getSiteId(), entity.getSiteId())
                || !java.util.Objects.equals(req.getMode(), entity.getMode())
                || !java.util.Objects.equals(req.getEffectiveDate(), entity.getEffectiveDate());
        if (pricingChanged) {
            assertPricingEditable(id);
        }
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
        assertPricingEditable(id);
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
        assertPricingEditable(schemeId);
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
        assertPricingEditable(schemeId);
        periodMapper.delete(new LambdaQueryWrapper<TariffTouPeriod>()
                .eq(TariffTouPeriod::getSchemeId, schemeId)
                .eq(TariffTouPeriod::getId, periodId));
    }

    // ==================== 阶梯档（tariff_step，配置 CRUD 非计费口径变更） ====================

    /**
     * 列出方案下阶梯档（按档位序号升序）。
     *
     * @param schemeId 方案ID
     * @return 阶梯档列表
     */
    public List<TariffStep> listSteps(Long schemeId) {
        getById(schemeId);
        return stepMapper.selectList(new LambdaQueryWrapper<TariffStep>()
                .eq(TariffStep::getSchemeId, schemeId)
                .orderByAsc(TariffStep::getStepIndex));
    }

    /**
     * 新增阶梯档（校验价格非负、lower < upper）。
     *
     * @param schemeId 方案ID
     * @param req      阶梯档请求
     * @return 落库实体
     */
    public TariffStep addStep(Long schemeId, TariffStepRequest req) {
        getById(schemeId);
        assertPricingEditable(schemeId);
        TariffStep s = new TariffStep();
        BeanUtils.copyProperties(req, s);
        validateStep(s);
        s.setSchemeId(schemeId);
        stepMapper.insert(s);
        return s;
    }

    /**
     * 更新阶梯档。
     *
     * @param schemeId 方案ID
     * @param stepId   阶梯档ID
     * @param req      阶梯档请求
     * @return 更新后实体
     */
    public TariffStep updateStep(Long schemeId, Long stepId, TariffStepRequest req) {
        mustStep(schemeId, stepId);
        assertPricingEditable(schemeId);
        TariffStep s = new TariffStep();
        BeanUtils.copyProperties(req, s);
        validateStep(s);
        s.setId(stepId);
        s.setSchemeId(schemeId);
        stepMapper.updateById(s);
        return s;
    }

    /**
     * 删除阶梯档。
     *
     * @param schemeId 方案ID
     * @param stepId   阶梯档ID
     */
    public void deleteStep(Long schemeId, Long stepId) {
        mustStep(schemeId, stepId);
        assertPricingEditable(schemeId);
        stepMapper.deleteById(stepId);
    }

    // ==================== 需量电价（tariff_demand，配置 CRUD 非计费口径变更） ====================

    /**
     * 列出方案下需量电价。
     *
     * @param schemeId 方案ID
     * @return 需量电价列表
     */
    public List<TariffDemand> listDemands(Long schemeId) {
        getById(schemeId);
        return demandMapper.selectList(new LambdaQueryWrapper<TariffDemand>()
                .eq(TariffDemand::getSchemeId, schemeId));
    }

    /**
     * 新增需量电价（校验价格非负、demandType 白名单）。
     *
     * @param schemeId 方案ID
     * @param req      需量请求
     * @return 落库实体
     */
    public TariffDemand addDemand(Long schemeId, TariffDemandRequest req) {
        getById(schemeId);
        assertPricingEditable(schemeId);
        validateDemand(req);
        TariffDemand d = new TariffDemand();
        d.setSchemeId(schemeId);
        d.setPricePerKw(req.getPricePerKw());
        d.setDemandType(req.getDemandType());
        demandMapper.insert(d);
        return d;
    }

    /**
     * 更新需量电价。
     *
     * @param schemeId 方案ID
     * @param demandId 需量ID
     * @param req      需量请求
     * @return 更新后实体
     */
    public TariffDemand updateDemand(Long schemeId, Long demandId, TariffDemandRequest req) {
        mustDemand(schemeId, demandId);
        assertPricingEditable(schemeId);
        validateDemand(req);
        TariffDemand d = new TariffDemand();
        d.setId(demandId);
        d.setSchemeId(schemeId);
        d.setPricePerKw(req.getPricePerKw());
        d.setDemandType(req.getDemandType());
        demandMapper.updateById(d);
        return d;
    }

    /**
     * 删除需量电价。
     *
     * @param schemeId 方案ID
     * @param demandId 需量ID
     */
    public void deleteDemand(Long schemeId, Long demandId) {
        mustDemand(schemeId, demandId);
        assertPricingEditable(schemeId);
        demandMapper.deleteById(demandId);
    }

    /** 阶梯档校验：价格非负；上限给定时 lower < upper */
    private void validateStep(TariffStep step) {
        if (step.getPrice() == null || step.getPrice().signum() < 0) {
            throw new BusinessException("阶梯单价不能为负");
        }
        if (step.getLowerKwh() == null || step.getLowerKwh().signum() < 0) {
            throw new BusinessException("阶梯下限电量不能为负");
        }
        // 上限字段经 BeanWrapper 读取，避免拼写属性名（字段名以实体为准）
        Object upper = new org.springframework.beans.BeanWrapperImpl(step)
                .getPropertyValue("upperKwh");
        if (upper instanceof BigDecimal u && u.compareTo(step.getLowerKwh()) <= 0) {
            throw new BusinessException("阶梯上限电量必须大于下限电量");
        }
    }

    /** 需量校验：价格非负；demandType 限 max/forecast */
    private void validateDemand(TariffDemandRequest req) {
        if (req.getPricePerKw().signum() < 0) {
            throw new BusinessException("需量单价不能为负");
        }
        if (!Set.of("max", "forecast").contains(req.getDemandType())) {
            throw new BusinessException("demandType 仅支持 max / forecast");
        }
    }

    private TariffStep mustStep(Long schemeId, Long stepId) {
        getById(schemeId);
        TariffStep s = stepMapper.selectById(stepId);
        if (s == null || !schemeId.equals(s.getSchemeId())) {
            throw new BusinessException(404, "阶梯档不存在: " + stepId);
        }
        return s;
    }

    private TariffDemand mustDemand(Long schemeId, Long demandId) {
        getById(schemeId);
        TariffDemand d = demandMapper.selectById(demandId);
        if (d == null || !schemeId.equals(d.getSchemeId())) {
            throw new BusinessException(404, "需量电价不存在: " + demandId);
        }
        return d;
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
