package com.energy.device.controller;

import com.energy.common.result.Result;
import com.energy.device.dto.ProductTemplateRequest;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.service.ProductTemplateService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 产品模板（物模型）接口。
 */
@RestController
@RequestMapping("/api/devices/products")
@RequiredArgsConstructor
public class ProductTemplateController {

    private final ProductTemplateService productTemplateService;

    /** 列表 */
    @GetMapping
    public Result<List<ProductTemplate>> list() {
        return Result.success(productTemplateService.list());
    }

    /** 按品类查询 */
    @GetMapping("/category/{category}")
    public Result<List<ProductTemplate>> listByCategory(@PathVariable String category) {
        return Result.success(productTemplateService.listByCategory(category));
    }

    /** 详情 */
    @GetMapping("/{id}")
    public Result<ProductTemplate> get(@PathVariable Long id) {
        return Result.success(productTemplateService.getById(id));
    }

    /** 新建（管理员：产品模板驱动协议编解码面） */
    @cn.dev33.satoken.annotation.SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = cn.dev33.satoken.annotation.SaMode.OR)
    @PostMapping
    public Result<ProductTemplate> create(@Valid @RequestBody ProductTemplateRequest req) {
        return Result.success(productTemplateService.create(req));
    }

    /** 更新（管理员） */
    @cn.dev33.satoken.annotation.SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = cn.dev33.satoken.annotation.SaMode.OR)
    @PutMapping("/{id}")
    public Result<ProductTemplate> update(@PathVariable Long id,
                                         @Valid @RequestBody ProductTemplateRequest req) {
        return Result.success(productTemplateService.update(id, req));
    }

    /** 删除（管理员） */
    @cn.dev33.satoken.annotation.SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = cn.dev33.satoken.annotation.SaMode.OR)
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        productTemplateService.delete(id);
        return Result.success();
    }
}
