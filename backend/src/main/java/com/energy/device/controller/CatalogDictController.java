package com.energy.device.controller;

import cn.dev33.satoken.annotation.SaCheckLogin;
import cn.dev33.satoken.annotation.SaCheckRole;
import com.energy.common.result.Result;
import com.energy.device.entity.DeviceType;
import com.energy.device.entity.Manufacturer;
import com.energy.device.service.CatalogDictService;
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
 * 产品目录上游维度接口：设备类型 + 厂商品牌（平台共享目录）。
 *
 * <p>读=登录即可（接入向导/产品目录/设备展示的选型联动面）；
 * 写=仅平台超管（共享目录资产，与产品/告警模板/电价模板先例同口径）。</p>
 */
@RestController
@RequestMapping("/api/devices/catalog")
@RequiredArgsConstructor
public class CatalogDictController {

    private final CatalogDictService catalogDictService;

    // ==================== 设备类型 ====================

    /** 设备类型列表（登录可读；includeDisabled=true 供管理页含停用行） */
    @SaCheckLogin
    @GetMapping("/types")
    public Result<List<DeviceType>> types(@RequestParam(defaultValue = "false") boolean includeDisabled) {
        return Result.success(catalogDictService.listTypes(includeDisabled));
    }

    /** 新建设备类型（仅超管） */
    @SaCheckRole("SUPER_ADMIN")
    @PostMapping("/types")
    public Result<DeviceType> createType(@RequestBody DeviceType t) {
        return Result.success(catalogDictService.createType(t));
    }

    /** 更新设备类型（仅超管） */
    @SaCheckRole("SUPER_ADMIN")
    @PutMapping("/types/{id}")
    public Result<DeviceType> updateType(@PathVariable Long id, @RequestBody DeviceType t) {
        return Result.success(catalogDictService.updateType(id, t));
    }

    /** 删除设备类型（仅超管；被产品引用时 409 引导停用） */
    @SaCheckRole("SUPER_ADMIN")
    @DeleteMapping("/types/{id}")
    public Result<Void> deleteType(@PathVariable Long id) {
        catalogDictService.deleteType(id);
        return Result.success();
    }

    // ==================== 厂商品牌 ====================

    /** 厂商列表（登录可读；includeDisabled=true 供管理页含停用行） */
    @SaCheckLogin
    @GetMapping("/manufacturers")
    public Result<List<Manufacturer>> manufacturers(@RequestParam(defaultValue = "false") boolean includeDisabled) {
        return Result.success(catalogDictService.listManufacturers(includeDisabled));
    }

    /** 新建厂商（仅超管） */
    @SaCheckRole("SUPER_ADMIN")
    @PostMapping("/manufacturers")
    public Result<Manufacturer> createManufacturer(@RequestBody Manufacturer m) {
        return Result.success(catalogDictService.createManufacturer(m));
    }

    /** 更新厂商（仅超管） */
    @SaCheckRole("SUPER_ADMIN")
    @PutMapping("/manufacturers/{id}")
    public Result<Manufacturer> updateManufacturer(@PathVariable Long id, @RequestBody Manufacturer m) {
        return Result.success(catalogDictService.updateManufacturer(id, m));
    }

    /** 删除厂商（仅超管；被产品引用时 409 引导停用） */
    @SaCheckRole("SUPER_ADMIN")
    @DeleteMapping("/manufacturers/{id}")
    public Result<Void> deleteManufacturer(@PathVariable Long id) {
        catalogDictService.deleteManufacturer(id);
        return Result.success();
    }
}
