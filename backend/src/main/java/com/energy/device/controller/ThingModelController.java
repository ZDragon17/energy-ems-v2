package com.energy.device.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import com.energy.common.exception.BusinessException;
import com.energy.common.result.Result;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.thingmodel.SunSpecPointMap;
import com.energy.device.thingmodel.SunSpecPointMapService;
import com.energy.device.thingmodel.ThingModelImportRequest;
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
    private final SunSpecPointMapService sunSpecPointMapService;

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
    @SaCheckRole("SUPER_ADMIN")
    @com.energy.system.aop.NoAudit("只读校验，不改数据")
    @PostMapping("/validate")
    public Result<Boolean> validate(@RequestBody PublishRequest req) {
        thingModelService.validate(req.getModelJson());
        return Result.success(true);
    }

    /**
     * 发布新版本（校验+兼容检查+快照）。
     */
    @SaCheckRole("SUPER_ADMIN")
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
    @SaCheckRole("SUPER_ADMIN")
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

    /** 保存 SunSpec 点位映射（全量替换；空列表 = 回落内置默认映射）。 */
    @SaCheckRole("SUPER_ADMIN")
    @PostMapping("/sunspec-map")
    public Result<List<SunSpecPointMap>> saveSunSpecMap(@PathVariable Long productId,
                                                        @RequestBody List<SunSpecPointMap> mappings) {
        sunSpecPointMapService.saveSunSpecMap(productId, mappings);
        return Result.success(sunSpecPointMapService.sunSpecMapOf(productId));
    }

    /** 查询 SunSpec 点位映射。 */
    @GetMapping("/sunspec-map")
    public Result<List<SunSpecPointMap>> sunSpecMap(@PathVariable Long productId) {
        return Result.success(sunSpecPointMapService.sunSpecMapOf(productId));
    }

    /** 派生请求 */
    @Data
    public static class DeriveRequest {
        private Long parentId;
        private int versionNo;
        private String name;
        private String manufacturer;
        private String model;
    }

    /** 从同类产品派生：复制指定版本的物模型 + 两套映射，新产品从 v1 开始。 */
    @SaCheckRole("SUPER_ADMIN")
    @PostMapping("/derive")
    public Result<ProductTemplate> derive(@RequestBody DeriveRequest req) {
        if (req == null || req.getParentId() == null) {
            throw new BusinessException("parentId 不能为空");
        }
        return Result.success(thingModelService.derive(req.getParentId(), req.getVersionNo(),
                req.getName(), req.getManufacturer(), req.getModel()));
    }

    /** 一键导入：物模型 JSON + 两套点位映射一次提交并发布。 */
    @SaCheckRole("SUPER_ADMIN")
    @PostMapping("/import")
    public Result<ThingModelVersion> importModel(@PathVariable Long productId,
                                                 @RequestBody ThingModelImportRequest req) {
        return Result.success(thingModelService.importModel(productId, req));
    }

    /** 发布前一致性预检（只读，不改数据）。 */
    @SaCheckRole("SUPER_ADMIN")
    @com.energy.system.aop.NoAudit("只读一致性校验，不改数据")
    @PostMapping("/check-consistency")
    public Result<List<String>> checkConsistency(@PathVariable Long productId,
                                                 @RequestBody PublishRequest req) {
        return Result.success(thingModelService.consistencyIssues(productId, req.getModelJson()));
    }

    /** 按版本回看两套映射（与物模型版本对齐）。 */
    @GetMapping("/version/{versionNo}/register-map")
    public Result<List<ThingRegisterMap>> registerMapOfVersion(@PathVariable Long productId,
                                                              @PathVariable int versionNo) {
        return Result.success(thingModelService.registerMapOf(productId, versionNo));
    }

    @GetMapping("/version/{versionNo}/sunspec-map")
    public Result<List<SunSpecPointMap>> sunSpecMapOfVersion(@PathVariable Long productId,
                                                            @PathVariable int versionNo) {
        return Result.success(sunSpecPointMapService.sunSpecMapOf(productId, versionNo));
    }
}
