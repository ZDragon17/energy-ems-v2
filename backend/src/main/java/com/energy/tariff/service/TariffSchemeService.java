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
    /** 模板行保护：平台模板（含改删/时段维护）仅平台侧经模板端点操作，站点方案端点不可触达。 */
    private void assertNotTemplate(TariffScheme entity) {
        if (entity.getIsTemplate() != null && entity.getIsTemplate() == 1) {
            if (!com.energy.common.context.TenantContextHolder.isSuperAdmin()) {
                throw new BusinessException(403, "平台电价模板仅平台方维护");
            }
        }
    }

    /** 写路径统一守卫：方案存在 + 站点归属（getById）+ 平台模板仅平台方维护（模板权威在平台）。 */
    private TariffScheme assertMutableScheme(Long schemeId) {
        TariffScheme entity = getById(schemeId);
        assertNotTemplate(entity);
        return entity;
    }

    private void assertPricingEditable(Long schemeId) {
        boolean snapshotted = snapshotProvider.stream().findFirst()
                .map(p -> p.isSnapshotted(schemeId)).orElse(false);
        if (snapshotted) {
            throw new BusinessException(409, "方案已参与计费，不可修改计费内容，请新建方案并设置生效日: " + schemeId);
        }
    }

    /**
     * 按站点列出方案（多租户收口：站点必须可见，防跨站读取他人费率）。
     *
     * @param siteId 站点ID
     * @return 列表
     */
    public List<TariffScheme> listBySite(Long siteId) {
        com.energy.common.context.TenantContext.assertSiteVisible(siteId);
        return schemeMapper.selectList(
                new LambdaQueryWrapper<TariffScheme>()
                        .eq(TariffScheme::getSiteId, siteId)
                        .orderByDesc(TariffScheme::getEffectiveDate));
    }

    /**
     * 按主键查（多租户收口：费率归属站点，跨站点读取直接拒绝）。
     *
     * @param id 主键
     * @return 实体
     */
    public TariffScheme getById(Long id) {
        TariffScheme entity = schemeMapper.selectById(id);
        if (entity == null) {
            throw new BusinessException(404, "费率方案不存在: " + id);
        }
        // 平台模板（site_id 为空）公共可读（客户引用模板需要先查看）；站点方案按站点守卫
        if (entity.getIsTemplate() != null && entity.getIsTemplate() == 1) {
            return entity;
        }
        com.energy.common.context.TenantContext.assertSiteVisible(entity.getSiteId());
        return entity;
    }

    /**
     * 新建平台电价模板（仅平台侧调用：site_id 置空，is_template=1）。
     *
     * @param req 请求（siteId 忽略）
     * @return 模板实体
     */
    public TariffScheme createTemplate(TariffSchemeRequest req) {
        // 模板与方案同守卫：demand 模板可建但 copyFromTemplate 拒绝引用——产出永远不可用的死数据
        assertModeSupported(req.getMode());
        TariffScheme entity = new TariffScheme();
        BeanUtils.copyProperties(req, entity);
        entity.setSiteId(null);
        entity.setTenantId(1L);
        entity.setIsTemplate(1);
        schemeMapper.insert(entity);
        return entity;
    }

    /** 平台电价模板列表（客户引用入口；平台侧维护）。 */
    public java.util.List<TariffScheme> listTemplates() {
        return schemeMapper.selectList(new LambdaQueryWrapper<TariffScheme>()
                .eq(TariffScheme::getIsTemplate, 1)
                .orderByDesc(TariffScheme::getId));
    }

    /**
     * 更新平台电价模板（仅超管调用；site_id 保持置空、is_template=1 平台行）。
     */
    public TariffScheme updateTemplate(Long id, TariffSchemeRequest req) {
        TariffScheme entity = schemeMapper.selectById(id);
        if (entity == null || entity.getIsTemplate() == null || entity.getIsTemplate() != 1) {
            throw new BusinessException(404, "电价模板不存在: " + id);
        }
        // 与 createTemplate 同守卫：demand 模式模板永远不可被引用
        assertModeSupported(req.getMode());
        BeanUtils.copyProperties(req, entity);
        entity.setId(id);
        entity.setSiteId(null);
        entity.setIsTemplate(1);
        entity.setTenantId(1L);
        schemeMapper.updateById(entity);
        return entity;
    }

    /**
     * 删除平台电价模板（仅超管调用；连同时段/阶梯/需量一并清理）。
     */
    @Transactional(rollbackFor = Exception.class)
    public void deleteTemplate(Long id) {
        TariffScheme entity = schemeMapper.selectById(id);
        if (entity == null || entity.getIsTemplate() == null || entity.getIsTemplate() != 1) {
            throw new BusinessException(404, "电价模板不存在: " + id);
        }
        periodMapper.delete(new LambdaQueryWrapper<TariffTouPeriod>()
                .eq(TariffTouPeriod::getSchemeId, id));
        stepMapper.delete(new LambdaQueryWrapper<TariffStep>()
                .eq(TariffStep::getSchemeId, id));
        demandMapper.delete(new LambdaQueryWrapper<TariffDemand>()
                .eq(TariffDemand::getSchemeId, id));
        schemeMapper.deleteById(id);
    }

    /**
     * 从平台模板一键引用：复制模板（含分时时段/阶梯）为绑定目标站点的客户方案。
     *
     * @param templateId 模板方案 ID
     * @param siteId     目标站点（须当前会话可见）
     * @return 新建的站点方案
     */
    @Transactional(rollbackFor = Exception.class)
    public TariffScheme copyFromTemplate(Long templateId, Long siteId) {
        TariffScheme tpl = schemeMapper.selectById(templateId);
        if (tpl == null || tpl.getIsTemplate() == null || tpl.getIsTemplate() != 1) {
            throw new BusinessException(404, "电价模板不存在: " + templateId);
        }
        // 引用即新建站点方案：demand 模板同样禁止，否则绕开方案新建守卫（走查 P1-3）
        assertModeSupported(tpl.getMode());
        com.energy.common.context.TenantContext.assertSiteVisible(siteId);
        // 模板完整性校验：无分时时段的模板禁止引用——否则站点方案空时段，
        // 下游 AI 充放电建议/计费全链路失败（第三轮走查 C1）
        List<TariffTouPeriod> periods = periodMapper.selectList(new LambdaQueryWrapper<TariffTouPeriod>()
                .eq(TariffTouPeriod::getSchemeId, templateId));
        if (periods.isEmpty()) {
            throw new BusinessException(400, "电价模板无分时时段，无法引用：请先在平台模板补充分时费率");
        }
        TariffScheme copy = new TariffScheme();
        copy.setTenantId(com.energy.common.context.TenantContext.getTenantId());
        copy.setSiteId(siteId);
        copy.setName(tpl.getName());
        copy.setMode(tpl.getMode());
        copy.setEffectiveDate(tpl.getEffectiveDate());
        copy.setIsTemplate(0);
        schemeMapper.insert(copy);
        for (TariffTouPeriod period : periods) {
            period.setId(null);
            period.setSchemeId(copy.getId());
            periodMapper.insert(period);
        }
        for (TariffStep step : stepMapper.selectList(new LambdaQueryWrapper<TariffStep>()
                .eq(TariffStep::getSchemeId, templateId))) {
            step.setId(null);
            step.setSchemeId(copy.getId());
            stepMapper.insert(step);
        }
        // 需量电价一并复制（模板含需量档时引用完整，防计费口径残缺）
        for (TariffDemand demand : demandMapper.selectList(new LambdaQueryWrapper<TariffDemand>()
                .eq(TariffDemand::getSchemeId, templateId))) {
            demand.setId(null);
            demand.setSchemeId(copy.getId());
            demandMapper.insert(demand);
        }
        return copy;
    }

    /**
     * 新建方案（多租户收口：目标站点必须可见，防给不可见站点建费率）。
     *
     * @param req 请求
     * @return 实体
     */
    public TariffScheme create(TariffSchemeRequest req) {
        // 平台模板创建走独立端点（SUPER_ADMIN）；此处一律为客户站点方案
        if (req.getSiteId() == null) {
            throw new BusinessException(400, "siteId 不能为空");
        }
        // 两部制（demand）计费口径未确认：计费链对 demand 直接抛错，禁止新建（走查 P1-3）
        assertModeSupported(req.getMode());
        TariffScheme entity = new TariffScheme();
        BeanUtils.copyProperties(req, entity);
        entity.setIsTemplate(0);
        entity.setTenantId(com.energy.common.context.TenantContext.getTenantId());
        com.energy.common.context.TenantContext.assertSiteVisible(req.getSiteId());
        schemeMapper.insert(entity);
        return entity;
    }

    /**
     * 更新方案（多租户收口：getById 已守卫旧站点；改挂站点时新站点也须可见）。
     *
     * @param id  主键
     * @param req 请求
     * @return 实体
     */
    public TariffScheme update(Long id, TariffSchemeRequest req) {
        TariffScheme entity = getById(id);
        assertNotTemplate(entity);
        // 存量 demand 方案保持不动（可改名/切换出去）；禁止新切换到 demand（走查 P1-3）
        if (!java.util.Objects.equals(req.getMode(), entity.getMode())) {
            assertModeSupported(req.getMode());
        }
        if (req.getSiteId() == null) {
            req.setSiteId(entity.getSiteId());
        }
        // 只改名称放行；站点/模式/生效日属计费口径
        boolean pricingChanged = !java.util.Objects.equals(req.getSiteId(), entity.getSiteId())
                || !java.util.Objects.equals(req.getMode(), entity.getMode())
                || !java.util.Objects.equals(req.getEffectiveDate(), entity.getEffectiveDate());
        if (pricingChanged) {
            assertPricingEditable(id);
        }
        if (req.getSiteId() != null && !java.util.Objects.equals(req.getSiteId(), entity.getSiteId())) {
            com.energy.common.context.TenantContext.assertSiteVisible(req.getSiteId());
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
        TariffScheme entity = getById(id);
        assertNotTemplate(entity);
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
        getById(schemeId);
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
    @Transactional(rollbackFor = Exception.class)
    public TariffTouPeriod addPeriod(Long schemeId, TouPeriodRequest req) {
        assertMutableScheme(schemeId);
        assertPricingEditable(schemeId);
        // 并发重叠守卫（R164 实证）：重叠校验是 check-then-insert（读列表比对），并发下
        // 多个同请求全部穿过校验入库 → 重叠时段使计费归属不确定。对方案行 SELECT FOR UPDATE
        // 串行化同方案的全部时段写操作（须在事务内——FOR UPDATE 锁随事务持有至提交/回滚，
        // 非事务 autocommit 下锁立即释放等于没锁）。
        periodMapper.lockSchemeRow(schemeId);
        validateTouPeriod(schemeId, req);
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
     * TOU 时段入参校验（P2 修复，此前零校验）：负单价直接产出负电费；periodType
     * 非白名单落平段静默；零长/重叠时段使「取第一条命中」的归属不确定。
     *
     * @param schemeId 方案
     * @param req      时段请求
     */
    private void validateTouPeriod(Long schemeId, TouPeriodRequest req) {
        if (req.getPrice() == null || req.getPrice().compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessException("时段单价不能为负: " + req.getPrice());
        }
        if (!Set.of("peak", "flat", "valley").contains(req.getPeriodType())) {
            throw new BusinessException("时段类型仅支持 peak / flat / valley: " + req.getPeriodType());
        }
        if (req.getStartTime() == null || req.getEndTime() == null
                || !req.getStartTime().isBefore(req.getEndTime())) {
            throw new BusinessException("时段起止非法（须 start < end，24:00 请按 23:59:59 收口）");
        }
        for (TariffTouPeriod exist : listPeriods(schemeId)) {
            boolean overlap = req.getStartTime().isBefore(exist.getEndTime())
                    && exist.getStartTime().isBefore(req.getEndTime());
            if (overlap) {
                throw new BusinessException(409, "时段与已有时段重叠: "
                        + exist.getStartTime() + "-" + exist.getEndTime());
            }
        }
    }

    /**
     * 删除时段。
     *
     * @param schemeId 方案ID
     * @param periodId 时段ID
     */
    public void deletePeriod(Long schemeId, Long periodId) {
        assertMutableScheme(schemeId);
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
        assertMutableScheme(schemeId);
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
        assertMutableScheme(schemeId);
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

    /**
     * 两部制（demand）计费口径未经业务确认前，禁止新建/切换到该模式：
     * 计费链 TariffQueryService 对 demand 直接抛异常，方案一旦落库日/月账单必然失败（走查 P1-3）。
     * 存量 demand 方案不在此拦截。
     */
    private void assertModeSupported(String mode) {
        if ("demand".equalsIgnoreCase(mode == null ? null : mode.trim())) {
            throw new BusinessException(400, "两部制计费口径未确认，暂不支持需量（demand）计费模式");
        }
    }

    private TariffStep mustStep(Long schemeId, Long stepId) {
        assertMutableScheme(schemeId);
        TariffStep s = stepMapper.selectById(stepId);
        if (s == null || !schemeId.equals(s.getSchemeId())) {
            throw new BusinessException(404, "阶梯档不存在: " + stepId);
        }
        return s;
    }

    private TariffDemand mustDemand(Long schemeId, Long demandId) {
        assertMutableScheme(schemeId);
        TariffDemand d = demandMapper.selectById(demandId);
        if (d == null || !schemeId.equals(d.getSchemeId())) {
            throw new BusinessException(404, "需量电价不存在: " + demandId);
        }
        return d;
    }

    /**
     * 返回站点当前生效方案（无则 404）。多租户收口：站点必须可见。
     *
     * @param siteId 站点ID
     * @return 方案
     */
    public TariffScheme currentScheme(Long siteId) {
        com.energy.common.context.TenantContext.assertSiteVisible(siteId);
        TariffScheme scheme = tariffQueryService.findEffectiveScheme(siteId);
        if (scheme == null) {
            throw new BusinessException(404, "站点未配置生效费率方案: siteId=" + siteId);
        }
        return scheme;
    }
}
