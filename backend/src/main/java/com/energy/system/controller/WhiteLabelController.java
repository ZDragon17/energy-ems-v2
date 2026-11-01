package com.energy.system.controller;

import com.energy.common.context.TenantContext;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import com.energy.system.dto.WhiteLabelUpdateReq;
import com.energy.system.dto.WhiteLabelVO;
import com.energy.system.service.ISysWhiteLabelService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 白标配置接口：登录态读写 + 公开只读。
 */
@RestController
public class WhiteLabelController {

    private final ISysWhiteLabelService whiteLabelService;

    /** 兜底租户ID（白标阶段单租户） */
    private static final long DEFAULT_TENANT_ID = 1L;

    /**
     * 构造注入白标服务。
     *
     * @param whiteLabelService 白标服务
     */
    public WhiteLabelController(ISysWhiteLabelService whiteLabelService) {
        this.whiteLabelService = whiteLabelService;
    }

    /**
     * 查询当前租户白标配置（登录态）。
     *
     * @return 白标配置
     */
    @GetMapping("/api/white-label")
    public Result<WhiteLabelVO> get() {
        return Result.success(whiteLabelService.getByTenant(currentTenantId()));
    }

    /**
     * 修改当前租户白标配置。
     *
     * @param req 新配置
     * @return 无数据
     */
    @OpLog(module = "白标配置", action = "修改白标")
    @cn.dev33.satoken.annotation.SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = cn.dev33.satoken.annotation.SaMode.OR)
    @PutMapping("/api/white-label")
    public Result<Void> update(@Valid @RequestBody WhiteLabelUpdateReq req) {
        whiteLabelService.update(req, currentTenantId());
        return Result.success();
    }

    /**
     * 公开查询白标配置（无需登录，供登录页加载）。
     *
     * @return 白标配置
     */
    @GetMapping("/api/white-label/public")
    public Result<WhiteLabelVO> publicGet() {
        return Result.success(whiteLabelService.getByTenant(currentTenantId()));
    }

    /**
     * 取当前租户ID；上下文未设置时兜底为 1。
     *
     * @return 租户ID
     */
    private Long currentTenantId() {
        Long tenantId = TenantContext.getTenantId();
        return tenantId == null ? DEFAULT_TENANT_ID : tenantId;
    }
}
