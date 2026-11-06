package com.energy.oneline;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.exception.BusinessException;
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

import java.util.List;
import java.util.Map;

/**
 * 一次图接口：列表/CRUD/发布/回退。
 *
 * <p>读站点级公共读（服务层站点守卫），写归后台；实时值不经过本控制器
 * （前端走 /api/realtime/stream 与设备状态接口）。</p>
 */
@RestController
@RequestMapping("/api/oneline")
@RequiredArgsConstructor
public class OneLineDiagramController {

    private final OneLineDiagramService service;

    @GetMapping
    public Result<List<OneLineDiagram>> list(@RequestParam Long siteId) {
        return Result.success(service.listBySite(siteId));
    }

    @GetMapping("/{id}")
    public Result<OneLineDiagram> detail(@PathVariable Long id) {
        return Result.success(service.mustGetOwned(id));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "一次图", action = "新建一次图")
    @PostMapping
    public Result<OneLineDiagram> create(@RequestBody Map<String, String> body) {
        String siteIdRaw = body.get("siteId");
        if (siteIdRaw == null || siteIdRaw.isBlank()) {
            throw new BusinessException(400, "siteId 不能为空");
        }
        return Result.success(service.create(Long.valueOf(siteIdRaw),
                body.get("name"), body.get("svgJson")));
    }

    /** 保存草稿。 */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "一次图", action = "保存一次图草稿")
    @PutMapping("/{id}/svg")
    public Result<OneLineDiagram> saveSvg(@PathVariable Long id, @RequestBody Map<String, String> body) {
        return Result.success(service.saveSvg(id, body.get("svgJson")));
    }

    /** 发布（svg → published）。 */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "一次图", action = "发布一次图")
    @PostMapping("/{id}/publish")
    public Result<OneLineDiagram> publish(@PathVariable Long id) {
        return Result.success(service.publish(id));
    }

    /** 草稿重置为已发布版本。 */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "一次图", action = "重置一次图草稿")
    @PostMapping("/{id}/reset")
    public Result<OneLineDiagram> resetToPublished(@PathVariable Long id) {
        return Result.success(service.resetToPublished(id));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "一次图", action = "删除一次图")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return Result.success();
    }
}
