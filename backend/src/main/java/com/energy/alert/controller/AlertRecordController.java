package com.energy.alert.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.alert.dto.AlertRecordVO;
import com.energy.alert.entity.AlertRecord;
import com.energy.alert.service.AlertRecordService;
import com.energy.common.result.Result;
import com.energy.common.support.SiteScopeSupport;
import com.energy.system.aop.OpLog;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 告警记录接口。
 */
@RestController
@RequestMapping("/api/alert/records")
@RequiredArgsConstructor
public class AlertRecordController {

    private final AlertRecordService alertRecordService;
    private final SiteScopeSupport siteScopeSupport;

    /**
     * 分页查询。
     *
     * @param siteId   站点ID
     * @param level    级别
     * @param status   状态
     * @param tenantId 可选租户ID（仅超管下钻：平台概览 → 租户 → 站点）
     * @param page     页码
     * @param size     每页大小
     * @return 分页
     */
    @GetMapping
    public Result<Page<AlertRecordVO>> page(@RequestParam(required = false) Long siteId,
                                            @RequestParam(required = false) String level,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) Long tenantId,
                                            @RequestParam(defaultValue = "1") long page,
                                            @RequestParam(defaultValue = "20") long size) {
        return Result.success(siteScopeSupport.withTenantSiteScope(
                tenantId, () -> alertRecordService.page(siteId, level, status, page, size)));
    }

    /**
     * 确认告警。
     *
     * <p>值班操作语义：站点守卫（assertSiteVisible）已由服务层强制，
     * 操作人经 {@link OpLog} 留痕。</p>
     *
     * @param id 记录ID
     * @return 记录
     */
    @OpLog(module = "告警", action = "确认告警")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/{id}/ack")
    public Result<AlertRecord> ack(@PathVariable Long id) {
        return Result.success(alertRecordService.ack(id));
    }

    /**
     * 恢复告警。
     *
     * <p>值班操作语义：站点守卫（assertSiteVisible）已由服务层强制，
     * 操作人经 {@link OpLog} 留痕。</p>
     *
     * @param id 记录ID
     * @return 记录
     */
    @OpLog(module = "告警", action = "恢复告警")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/{id}/recover")
    public Result<AlertRecord> recover(@PathVariable Long id) {
        return Result.success(alertRecordService.recover(id));
    }

    /**
     * 批量恢复（值班批量操作，R47 实测：告警风暴后逐条点恢复不可接受）。
     * 逐条复用单条守卫与幂等语义；单条失败跳过不中断。
     *
     * @param body {ids: number[]}
     * @return 实际恢复条数
     */
    @OpLog(module = "告警", action = "批量恢复告警")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/batch-recover")
    public Result<Integer> batchRecover(@RequestBody Map<String, List<Long>> body) {
        List<Long> ids = body == null ? List.of() : body.getOrDefault("ids", List.of());
        return Result.success(alertRecordService.recoverBatch(ids));
    }
}
