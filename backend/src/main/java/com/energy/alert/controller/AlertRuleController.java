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
import java.util.Map;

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
     * 重排序（画板拖拽持久化）：ids 顺序即目标顺序。
     *
     * @param body 含有序 ids 的请求体
     * @return 无数据
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/sort")
    public Result<Void> reorder(@RequestBody Map<String, List<Long>> body) {
        alertRuleService.reorder(body.get("ids"));
        return Result.success();
    }

    /**
     * 更新（PUT 全量替换语义）：请求体省略 siteId / deviceId / messageTpl 即清空为
     * 全部站点 / 全部设备 / 默认文案；需要局部修改的调用方应先取全量再回传。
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

    // ==================== 平台告警规则模板（平台维护，客户参考 + 一键引用） ====================

    /** 平台模板列表（登录即可读——模板是平台发布的权威配置参考） */
    @GetMapping("/templates")
    public Result<List<AlertRule>> templates() {
        return Result.success(alertRuleService.listTemplates());
    }

    /** 新建平台模板（仅 SUPER_ADMIN——模板是平台权威数据） */
    @SaCheckRole("SUPER_ADMIN")
    @PostMapping("/templates")
    public Result<AlertRule> createTemplate(@RequestBody AlertRuleRequest req) {
        return Result.success(alertRuleService.createTemplate(req));
    }

    /** 更新平台模板（仅 SUPER_ADMIN） */
    @SaCheckRole("SUPER_ADMIN")
    @PutMapping("/templates/{id}")
    public Result<AlertRule> updateTemplate(@PathVariable Long id, @RequestBody AlertRuleRequest req) {
        return Result.success(alertRuleService.updateTemplate(id, req));
    }

    /** 删除平台模板（仅 SUPER_ADMIN） */
    @SaCheckRole("SUPER_ADMIN")
    @DeleteMapping("/templates/{id}")
    public Result<Void> deleteTemplate(@PathVariable Long id) {
        alertRuleService.deleteTemplate(id);
        return Result.success();
    }

    /**
     * 一键引用：从平台模板复制为当前租户规则（siteId 可选——默认全部站点兜底）。
     * 平台模板写归 SUPER_ADMIN，引用复制是客户自服务（租户管理员 admin 角色可调）。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/templates/{id}/copy")
    public Result<AlertRule> copyFromTemplate(@PathVariable Long id,
                                              @RequestParam(required = false) Long siteId) {
        return Result.success(alertRuleService.copyFromTemplate(id, siteId));
    }
}
