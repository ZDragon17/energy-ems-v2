package com.energy.alert.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.alert.dto.AlertRuleRequest;
import com.energy.alert.entity.AlertRule;
import com.energy.alert.service.AlertRuleService;
import com.energy.common.result.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 告警规则接口。
 */
@RestController
@RequestMapping("/api/alert/rules")
@RequiredArgsConstructor
public class AlertRuleController {

    private final AlertRuleService alertRuleService;

    /**
     * 列表。
     *
     * @param siteId 站点ID
     * @return 规则列表
     */
    @GetMapping
    public Result<List<AlertRule>> list(@RequestParam(required = false) Long siteId) {
        return Result.success(alertRuleService.list(siteId));
    }

    /**
     * 创建。
     *
     * @param req 请求
     * @return 规则
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping
    public Result<AlertRule> create(@RequestBody AlertRuleRequest req) {
        return Result.success(alertRuleService.create(req));
    }

    /**
     * 更新。
     *
     * @param id  规则ID
     * @param req 请求
     * @return 规则
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/{id}")
    public Result<AlertRule> update(@PathVariable Long id, @RequestBody AlertRuleRequest req) {
        return Result.success(alertRuleService.update(id, req));
    }

    /**
     * 删除。
     *
     * @param id 规则ID
     * @return 成功
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        alertRuleService.delete(id);
        return Result.success();
    }
}
