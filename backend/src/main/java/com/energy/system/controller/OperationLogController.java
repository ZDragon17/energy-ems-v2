package com.energy.system.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.result.Result;
import com.energy.system.entity.SysOperationLog;
import com.energy.system.service.ISysOperationLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 操作日志查询接口。
 *
 * <p>此前日志只有 AOP 切面写入、无查询入口，前端管理页裸调 /api/operation-logs
 * 一直 404（E2E 发现）。此处补齐只读查询，与用户/角色管理同权限模型。</p>
 */
@RestController
@RequestMapping("/api/operation-logs")
@RequiredArgsConstructor
@SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
public class OperationLogController {

    private final ISysOperationLogService operationLogService;

    /**
     * 分页查询操作日志。
     *
     * @param username 操作人（模糊）
     * @param module   模块名
     * @param page     页码
     * @param size     每页大小
     * @return 分页结果
     */
    @GetMapping
    public Result<Page<SysOperationLog>> page(@RequestParam(required = false) String username,
                                              @RequestParam(required = false) String module,
                                              @RequestParam(defaultValue = "1") long page,
                                              @RequestParam(defaultValue = "20") long size) {
        LambdaQueryWrapper<SysOperationLog> q = new LambdaQueryWrapper<>();
        // 租户隔离（与 pageUsers/pageRoles 同口径）：租户侧只读本租户审计日志
        if (com.energy.common.context.TenantContextHolder.isTenantScoped()) {
            q.eq(SysOperationLog::getTenantId, com.energy.common.context.TenantContext.getTenantId());
        }
        if (username != null && !username.isBlank()) {
            q.like(SysOperationLog::getUsername, username);
        }
        if (module != null && !module.isBlank()) {
            q.eq(SysOperationLog::getModule, module);
        }
        q.orderByDesc(SysOperationLog::getId);
        return Result.success(operationLogService.page(new Page<>(page, size), q));
    }
}
