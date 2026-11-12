package com.energy.system.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import com.energy.system.dto.CreateTenantReq;
import com.energy.system.dto.TenantVO;
import com.energy.system.dto.WhiteLabelUpdateReq;
import com.energy.system.service.TenantService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 客户管理接口（平台方计费与客户开通全流程）：租户主表 + 开通向导 + 白标配置。
 *
 * <p>门禁：类级 {@code @SaCheckRole("SUPER_ADMIN")}——开通客户、改客户品牌是平台方计费动作；
 * 模块层 {@code ModuleAccessRules.any("/api/tenants/**", "admin")} 额外要求平台管理模块。
 * 付费模块开通/续费/吊销复用 /api/licenses/*（同 SUPER_ADMIN 门）。</p>
 */
@RestController
@RequestMapping("/api/tenants")
@SaCheckRole("SUPER_ADMIN")
@RequiredArgsConstructor
public class TenantController {

    private final TenantService tenantService;

    /** 客户列表（含站点数/模块数/管理员/白标名摘要）。 */
    @GetMapping
    public Result<List<TenantVO>> list() {
        return Result.success(tenantService.list());
    }

    /** 开通客户（租户 + 管理员账号 + 免费模块默认开通 + 勾选付费模块 + 白标）。 */
    @PostMapping
    @OpLog(module = "客户管理", action = "开通客户")
    public Result<Long> create(@Valid @RequestBody CreateTenantReq req) {
        return Result.success(tenantService.createTenant(req));
    }

    /** 更新客户基本信息。 */
    @PutMapping("/{id}")
    @OpLog(module = "客户管理", action = "更新客户")
    public Result<Void> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        tenantService.updateTenant(id, body);
        return Result.success();
    }

    /**
     * 重置客户管理员密码（客户账号归客户门户维护，平台只代为重置；
     * 目标账号下次登录强制改密、现有会话即时撤销）。入参 key 为 password，操作日志按键名脱敏。
     */
    @PostMapping("/{id}/admin/reset-password")
    @OpLog(module = "客户管理", action = "重置客户管理员密码")
    public Result<String> resetAdminPassword(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return Result.success(tenantService.resetAdminPassword(id, body.get("password")));
    }

    /** 查询客户白标配置（平台代配回显；此前对话框只能填假默认值，保存即覆盖已配置项）。 */
    @GetMapping("/{id}/white-label")
    public Result<com.energy.system.dto.WhiteLabelVO> getWhiteLabel(@PathVariable Long id) {
        return Result.success(tenantService.getWhiteLabel(id));
    }

    /** 配置客户白标（平台代配；客户开通子功能入口）。 */
    @PutMapping("/{id}/white-label")
    @OpLog(module = "客户管理", action = "配置客户白标")
    public Result<Void> updateWhiteLabel(@PathVariable Long id,
                                         @Valid @RequestBody WhiteLabelUpdateReq req) {
        tenantService.updateWhiteLabel(id, req);
        return Result.success();
    }
}
