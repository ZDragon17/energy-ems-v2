package com.energy.tariff.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.tariff.dto.TariffSchemeRequest;
import com.energy.tariff.dto.TouPeriodRequest;
import com.energy.tariff.entity.TariffScheme;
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
}
