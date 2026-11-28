package com.energy.revenue.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.result.Result;
import com.energy.revenue.dto.ShadowDeviceMappingRequest;
import com.energy.revenue.entity.ShadowDeviceMapping;
import com.energy.revenue.service.ShadowDeviceMappingService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 影子结算外部设备映射接口（/api/revenue/** = revenue 模块）。
 *
 * <p>读走登录 + 站点守卫；写（建/改/停）限 SUPER_ADMIN/admin，
 * 映射是对账主数据，误改会破坏影子结算证据链。</p>
 */
@RestController
@RequestMapping("/api/revenue/shadow-device-mappings")
@RequiredArgsConstructor
public class ShadowDeviceMappingController {

    private final ShadowDeviceMappingService shadowDeviceMappingService;

    /**
     * 分页查询映射。
     */
    @GetMapping
    public Result<Page<ShadowDeviceMapping>> page(@RequestParam(required = false) Long siteId,
                                                  @RequestParam(required = false) String sourceSystem,
                                                  @RequestParam(required = false) String dataScope,
                                                  @RequestParam(defaultValue = "1") long page,
                                                  @RequestParam(defaultValue = "20") long size) {
        return Result.success(shadowDeviceMappingService.page(siteId, sourceSystem, dataScope, page, size));
    }

    /**
     * 按外部编号解析生效映射。
     */
    @GetMapping("/resolve")
    public Result<ShadowDeviceMapping> resolve(@RequestParam String sourceSystem,
                                               @RequestParam String externalDeviceId,
                                               @RequestParam String dataScope) {
        return Result.success(shadowDeviceMappingService.resolve(sourceSystem, externalDeviceId, dataScope));
    }

    /**
     * 创建映射。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping
    public Result<ShadowDeviceMapping> create(@RequestBody ShadowDeviceMappingRequest req) {
        return Result.success(shadowDeviceMappingService.create(req));
    }

    /**
     * 更新映射。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/{id}")
    public Result<ShadowDeviceMapping> update(@PathVariable Long id,
                                              @RequestBody ShadowDeviceMappingRequest req) {
        return Result.success(shadowDeviceMappingService.update(id, req));
    }

    /**
     * 停用映射。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/{id}/retire")
    public Result<ShadowDeviceMapping> retire(@PathVariable Long id) {
        return Result.success(shadowDeviceMappingService.retire(id));
    }
}
