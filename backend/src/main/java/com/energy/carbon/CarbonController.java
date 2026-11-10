package com.energy.carbon;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 能碳接口：碳排序列 + 排放因子维护。
 *
 * <p>读站点级公共读（服务层站点守卫）；因子维护归后台。</p>
 */
@RestController
@RequestMapping("/api/carbon")
@RequiredArgsConstructor
public class CarbonController {

    private final CarbonService service;

    /** 日粒度碳排序列（窗口为完整自然日语义，[start, end)）。 */
    @GetMapping("/monthly")
    public Result<Map<String, Object>> monthly(
            @RequestParam Long siteId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end) {
        return Result.success(service.monthly(siteId, start, end));
    }

    /** 排放因子列表（admin 维护）。 */
    @GetMapping("/factors")
    public Result<List<EmissionFactor>> factors() {
        return Result.success(service.factors());
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "能碳", action = "新增排放因子")
    @PostMapping("/factors")
    public Result<EmissionFactor> createFactor(@RequestBody EmissionFactor req) {
        return Result.success(service.createFactor(req));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "能碳", action = "修改排放因子")
    @PutMapping("/factors/{id}")
    public Result<EmissionFactor> updateFactor(@PathVariable Long id, @RequestBody EmissionFactor req) {
        return Result.success(service.updateFactor(id, req));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "能碳", action = "删除排放因子")
    @DeleteMapping("/factors/{id}")
    public Result<Void> deleteFactor(@PathVariable Long id) {
        service.deleteFactor(id);
        return Result.success();
    }
}
