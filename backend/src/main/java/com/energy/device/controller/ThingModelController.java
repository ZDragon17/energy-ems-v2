package com.energy.device.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.exception.BusinessException;
import com.energy.common.result.Result;
import com.energy.device.thingmodel.ThingModelService;
import com.energy.device.thingmodel.ThingModelVersion;
import com.energy.device.thingmodel.ThingRegisterMap;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 物模型注册与版本化接口（M2.2）。
 */
@RestController
@RequestMapping("/api/devices/products/{productId}/thing-model")
@RequiredArgsConstructor
public class ThingModelController {

    private final ThingModelService thingModelService;

    /** 发布请求 */
    @Data
    public static class PublishRequest {
        private String modelJson;
        /** 存在不兼容变更时须置 true */
        private boolean force;
    }

    /**
     * 校验物模型结构（发布前预检）。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/validate")
    public Result<Boolean> validate(@RequestBody PublishRequest req) {
        thingModelService.validate(req.getModelJson());
        return Result.success(true);
    }

    /**
     * 发布新版本（校验+兼容检查+快照）。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/publish")
    public Result<ThingModelVersion> publish(@PathVariable Long productId,
                                        @RequestBody PublishRequest req) {
        return Result.success(thingModelService.publish(productId, req.getModelJson(), req.isForce()));
    }

    /**
     * 版本历史（新→旧）。
     */
    @GetMapping("/versions")
    public Result<List<ThingModelVersion>> versions(@PathVariable Long productId) {
        return Result.success(thingModelService.versions(productId));
    }

    /**
     * 当前生效版本。
     */
    @GetMapping("/latest")
    public Result<ThingModelVersion> latest(@PathVariable Long productId) {
        return Result.success(thingModelService.latest(productId));
    }

    /**
     * 保存寄存器映射（全量替换）。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/register-map")
    public Result<List<ThingRegisterMap>> saveRegisterMap(@PathVariable Long productId,
                                                     @RequestBody List<ThingRegisterMap> mappings) {
        if (mappings == null) {
            throw new BusinessException("mappings 不能为空");
        }
        thingModelService.saveRegisterMap(productId, mappings);
        return Result.success(thingModelService.registerMapOf(productId));
    }

    /**
     * 查询寄存器映射。
     */
    @GetMapping("/register-map")
    public Result<List<ThingRegisterMap>> registerMap(@PathVariable Long productId) {
        return Result.success(thingModelService.registerMapOf(productId));
    }
}
