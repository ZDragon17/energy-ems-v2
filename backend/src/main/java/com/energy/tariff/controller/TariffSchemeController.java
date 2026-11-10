package com.energy.tariff.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.tariff.dto.TariffDemandRequest;
import com.energy.tariff.dto.TariffSchemeRequest;
import com.energy.tariff.dto.TariffStepRequest;
import com.energy.tariff.dto.TouPeriodRequest;
import com.energy.tariff.entity.TariffDemand;
import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.entity.TariffStep;
import com.energy.tariff.entity.TariffTouPeriod;
import com.energy.tariff.service.TariffSchemeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 费率方案管理接口。
 */
@RestController
@RequestMapping("/api/tariff")
@RequiredArgsConstructor
public class TariffSchemeController {

    private final TariffSchemeService schemeService;

    /** 按站点列出方案 */
    @GetMapping("/sites/{siteId}/schemes")
    public Result<List<TariffScheme>> listBySite(@PathVariable Long siteId) {
        return Result.success(schemeService.listBySite(siteId));
    }

    /** 站点当前生效方案 */
    @GetMapping("/sites/{siteId}/scheme")
    public Result<TariffScheme> current(@PathVariable Long siteId) {
        return Result.success(schemeService.currentScheme(siteId));
    }

    /** 详情 */
    @GetMapping("/schemes/{id}")
    public Result<TariffScheme> get(@PathVariable Long id) {
        return Result.success(schemeService.getById(id));
    }

    /** 新建（管理员：费率直接决定计费金额） */
    /** 平台电价模板列表（客户引用入口；登录即可读，模块门 admin|asset）。 */
    @GetMapping("/templates")
    public Result<List<TariffScheme>> templates() {
        return Result.success(schemeService.listTemplates());
    }

    /** 新建平台电价模板（仅 SUPER_ADMIN——模板是平台权威数据）。 */
    @SaCheckRole("SUPER_ADMIN")
    @PostMapping("/templates")
    public Result<TariffScheme> createTemplate(@Valid @RequestBody TariffSchemeRequest req) {
        return Result.success(schemeService.createTemplate(req));
    }

    /** 从平台模板一键引用为客户站点方案（复制时段/阶梯，绑定目标站点）。 */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/templates/{templateId}/copy")
    public Result<TariffScheme> copyFromTemplate(@PathVariable Long templateId,
                                                 @RequestParam Long siteId) {
        return Result.success(schemeService.copyFromTemplate(templateId, siteId));
    }

    /** 更新平台电价模板（仅 SUPER_ADMIN） */
    @SaCheckRole("SUPER_ADMIN")
    @PutMapping("/templates/{id}")
    public Result<TariffScheme> updateTemplate(@PathVariable Long id,
                                               @Valid @RequestBody TariffSchemeRequest req) {
        return Result.success(schemeService.updateTemplate(id, req));
    }

    /** 删除平台电价模板（仅 SUPER_ADMIN；连同时段/阶梯/需量清理） */
    @SaCheckRole("SUPER_ADMIN")
    @DeleteMapping("/templates/{id}")
    public Result<Void> deleteTemplate(@PathVariable Long id) {
        schemeService.deleteTemplate(id);
        return Result.success();
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/schemes")
    public Result<TariffScheme> create(@Valid @RequestBody TariffSchemeRequest req) {
        return Result.success(schemeService.create(req));
    }

    /** 更新（管理员：费率直接决定计费金额） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/schemes/{id}")
    public Result<TariffScheme> update(@PathVariable Long id,
                                        @Valid @RequestBody TariffSchemeRequest req) {
        return Result.success(schemeService.update(id, req));
    }

    /** 删除（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @DeleteMapping("/schemes/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        schemeService.delete(id);
        return Result.success();
    }

    /** 列出方案下时段 */
    @GetMapping("/schemes/{id}/periods")
    public Result<List<TariffTouPeriod>> listPeriods(@PathVariable Long id) {
        return Result.success(schemeService.listPeriods(id));
    }

    /** 新增时段（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/schemes/{id}/periods")
    public Result<TariffTouPeriod> addPeriod(@PathVariable Long id,
                                             @Valid @RequestBody TouPeriodRequest req) {
        return Result.success(schemeService.addPeriod(id, req));
    }

    /** 删除时段（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @DeleteMapping("/schemes/{id}/periods/{periodId}")
    public Result<Void> deletePeriod(@PathVariable Long id, @PathVariable Long periodId) {
        schemeService.deletePeriod(id, periodId);
        return Result.success();
    }

    // ==================== 阶梯档（tariff_step） ====================

    /** 列出方案下阶梯档 */
    @GetMapping("/schemes/{id}/steps")
    public Result<List<TariffStep>> listSteps(@PathVariable Long id) {
        return Result.success(schemeService.listSteps(id));
    }

    /** 新增阶梯档（管理员，价格非负 + lower<upper 校验在服务层） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/schemes/{id}/steps")
    public Result<TariffStep> addStep(@PathVariable Long id,
                                      @Valid @RequestBody TariffStepRequest req) {
        return Result.success(schemeService.addStep(id, req));
    }

    /** 更新阶梯档（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/schemes/{id}/steps/{stepId}")
    public Result<TariffStep> updateStep(@PathVariable Long id, @PathVariable Long stepId,
                                         @Valid @RequestBody TariffStepRequest req) {
        return Result.success(schemeService.updateStep(id, stepId, req));
    }

    /** 删除阶梯档（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @DeleteMapping("/schemes/{id}/steps/{stepId}")
    public Result<Void> deleteStep(@PathVariable Long id, @PathVariable Long stepId) {
        schemeService.deleteStep(id, stepId);
        return Result.success();
    }

    // ==================== 需量电价（tariff_demand） ====================

    /** 列出方案下需量电价 */
    @GetMapping("/schemes/{id}/demands")
    public Result<List<TariffDemand>> listDemands(@PathVariable Long id) {
        return Result.success(schemeService.listDemands(id));
    }

    /** 新增需量电价（管理员，价格非负 + demandType 白名单校验在服务层） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/schemes/{id}/demands")
    public Result<TariffDemand> addDemand(@PathVariable Long id,
                                          @Valid @RequestBody TariffDemandRequest req) {
        return Result.success(schemeService.addDemand(id, req));
    }

    /** 更新需量电价（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/schemes/{id}/demands/{demandId}")
    public Result<TariffDemand> updateDemand(@PathVariable Long id, @PathVariable Long demandId,
                                             @Valid @RequestBody TariffDemandRequest req) {
        return Result.success(schemeService.updateDemand(id, demandId, req));
    }

    /** 删除需量电价（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @DeleteMapping("/schemes/{id}/demands/{demandId}")
    public Result<Void> deleteDemand(@PathVariable Long id, @PathVariable Long demandId) {
        schemeService.deleteDemand(id, demandId);
        return Result.success();
    }
}
