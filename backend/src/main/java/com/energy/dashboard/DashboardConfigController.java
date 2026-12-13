package com.energy.dashboard;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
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
 * 可配置看板接口：列表/默认看板/草稿保存/发布。
 *
 * <p>读写归 bigscreen/admin 模块（ModuleAccessRules）；大屏页与设计器共用。</p>
 */
@RestController
@RequestMapping("/api/dashboards")
@RequiredArgsConstructor
public class DashboardConfigController {

    private final DashboardConfigService service;

    /** 看板列表（租户内）。 */
    @GetMapping
    public Result<List<DashboardConfig>> list() {
        return Result.success(service.list());
    }

    /** 默认看板（大屏页加载用；无配置时前端回退内置布局）。 */
    @GetMapping("/default")
    public Result<DashboardConfig> defaultBoard() {
        return Result.success(service.defaultBoard());
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping
    public Result<DashboardConfig> create(@RequestBody Map<String, String> body) {
        return Result.success(service.create(body.get("name"), body.get("draftJson")));
    }

    /** 保存草稿。 */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/{id}/draft")
    public Result<DashboardConfig> saveDraft(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return Result.success(service.saveDraft(id, body.get("draftJson")));
    }

    /** 发布（draft → published）。 */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/{id}/publish")
    public Result<DashboardConfig> publish(@PathVariable Long id) {
        return Result.success(service.publish(id));
    }

    /** 删除看板（R138 走查补：此前误建/残留看板无清理路径，defaultBoard 恒取 id 最小条会被劫持）。 */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @org.springframework.web.bind.annotation.DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return Result.success();
    }
}
