package com.energy.compute;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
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

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 虚拟点位接口（虚拟电表 / 公式计算）。
 *
 * <p>读（列表/曲线）为站点级公共读（服务层 assertSiteVisible 隔离），
 * 写归后台管理（admin/SUPER_ADMIN 角色门，与菜单「虚拟电表」页面限 admin 一致）。</p>
 */
@RestController
@RequestMapping("/api/computed-points")
@RequiredArgsConstructor
public class ComputedPointController {

    private final ComputedPointService service;

    /** 站点虚拟点位列表。 */
    @GetMapping
    public Result<List<ComputedPoint>> list(@RequestParam Long siteId) {
        return Result.success(service.listBySite(siteId));
    }

    /** 新建（表达式语法非法/编码重复直接拒绝）；配置属后台管理，仅管理员。 */
    @PostMapping
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "虚拟电表", action = "新建虚拟点位")
    public Result<ComputedPoint> create(@RequestBody ComputedPoint req) {
        return Result.success(service.create(req));
    }

    /** 更新（全量替换）；仅管理员。 */
    @PutMapping("/{id}")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "虚拟电表", action = "修改虚拟点位")
    public Result<ComputedPoint> update(@PathVariable Long id, @RequestBody ComputedPoint req) {
        return Result.success(service.update(id, req));
    }

    /** 删除（逻辑删）；仅管理员。 */
    @DeleteMapping("/{id}")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "虚拟电表", action = "删除虚拟点位")
    public Result<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return Result.success();
    }

    /**
     * 点位取数曲线。
     *
     * @param siteId 站点
     * @param code   点位编码
     * @param start  起始（含，可选，默认 end 前 24h；day 粒度对齐到完整自然日）
     * @param end    结束（不含，可选，默认下一整点）
     * @return [{time, value, unit}]；value 为 null 表示该桶缺数（引用缺数或除零）
     */
    @GetMapping("/values")
    public Result<List<Map<String, Object>>> values(@RequestParam Long siteId,
                                                    @RequestParam String code,
                                                    @RequestParam(required = false)
                                                    @org.springframework.format.annotation.DateTimeFormat(
                                                            iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
                                                    LocalDateTime start,
                                                    @RequestParam(required = false)
                                                    @org.springframework.format.annotation.DateTimeFormat(
                                                            iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME)
                                                    LocalDateTime end) {
        return Result.success(service.values(siteId, code, start, end));
    }
}
