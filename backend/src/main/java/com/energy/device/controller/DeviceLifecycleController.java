package com.energy.device.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.baomidou.mybatisplus.core.toolkit.StringUtils;
import com.energy.common.exception.BusinessException;
import com.energy.common.result.Result;
import com.energy.device.lifecycle.DeviceAssetRecord;
import com.energy.device.lifecycle.DeviceLifecycleService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 设备生命周期与资产档案接口（M2.5）。
 */
@RestController
@RequestMapping("/api/devices/{id}")
@RequiredArgsConstructor
public class DeviceLifecycleController {

    private final DeviceLifecycleService lifecycleService;

    /** 报废请求 */
    @Data
    public static class ScrapRequest {
        private String reason;
        private String operator;
    }

    /** 档案登记请求 */
    @Data
    public static class AssetRecordRequest {
        private String recordType;
        private String content;
        private String operator;
    }

    /**
     * 设备档案时间线（新→旧）。
     */
    @GetMapping("/asset-records")
    public Result<List<DeviceAssetRecord>> assetRecords(@PathVariable Long id) {
        return Result.success(lifecycleService.assetRecords(id));
    }

    /**
     * 生命周期事件列表（新→旧）。
     */
    @GetMapping("/lifecycle-events")
    public Result<List<com.energy.device.lifecycle.DeviceLifecycleEvent>> lifecycleEvents(@PathVariable Long id) {
        return Result.success(lifecycleService.events(id));
    }

    /**
     * 登记资产档案（采购/安装/维保/巡检/更换）。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/asset-records")
    public Result<DeviceAssetRecord> addAssetRecord(@PathVariable Long id,
                                               @RequestBody AssetRecordRequest req) {
        if (StringUtils.isBlank(req.getRecordType()) || StringUtils.isBlank(req.getContent())) {
            throw new BusinessException("recordType 与 content 必填");
        }
        return Result.success(lifecycleService.addAssetRecord(id, req.getRecordType(), req.getContent(), req.getOperator()));
    }

    /**
     * 报废设备（终态不可逆，需确认调用）。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/scrap")
    public Result<Void> scrap(@PathVariable Long id, @RequestBody ScrapRequest req) {
        if (req.getReason() == null || req.getReason().isBlank()) {
            throw new BusinessException("报废原因必填");
        }
        lifecycleService.scrap(id, req.getReason(), req.getOperator());
        return Result.success();
    }

    /** 概览卡片：档案+事件合并计数 */
    @GetMapping("/lifecycle-summary")
    public Result<Map<String, Long>> summary(@PathVariable Long id) {
        return Result.success(Map.of(
                "assetRecords", (long) lifecycleService.assetRecords(id).size(),
                "events", (long) lifecycleService.events(id).size()));
    }
}
