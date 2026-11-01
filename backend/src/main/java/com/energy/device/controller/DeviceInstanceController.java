package com.energy.device.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.device.dto.CommandRequest;
import com.energy.device.dto.DeviceInstanceRequest;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.service.DeviceCommandService;
import com.energy.device.service.DeviceInstanceService;
import com.energy.device.service.TelemetryService;
import jakarta.validation.Valid;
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
 * 设备实例接口。
 */
@RestController
@RequestMapping("/api/devices")
@RequiredArgsConstructor
public class DeviceInstanceController {

    private final DeviceInstanceService deviceInstanceService;
    private final TelemetryService telemetryService;
    private final DeviceCommandService deviceCommandService;

    /** 列表（按站点/产品/状态过滤） */
    @GetMapping
    public Result<List<DeviceInstance>> list(@RequestParam(required = false) Long siteId,
                                            @RequestParam(required = false) Long productId,
                                            @RequestParam(required = false) String status) {
        return Result.success(deviceInstanceService.list(siteId, productId, status));
    }

    /** 详情 */
    @GetMapping("/{id}")
    public Result<DeviceInstance> get(@PathVariable Long id) {
        return Result.success(deviceInstanceService.getById(id));
    }

    /** 新建（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping
    public Result<DeviceInstance> create(@Valid @RequestBody DeviceInstanceRequest req) {
        return Result.success(deviceInstanceService.create(req));
    }

    /** 更新（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/{id}")
    public Result<DeviceInstance> update(@PathVariable Long id,
                                         @Valid @RequestBody DeviceInstanceRequest req) {
        return Result.success(deviceInstanceService.update(id, req));
    }

    /** 删除（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        deviceInstanceService.delete(id);
        return Result.success();
    }

    /** 实时状态（读 Redis） */
    @GetMapping("/{id}/state")
    public Result<Map<Object, Object>> state(@PathVariable Long id) {
        return Result.success(deviceInstanceService.readRealtimeState(id));
    }

    /** 远程下发命令（管理员：物理控制面，任意用户可触发即实体设备风险） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/{id}/command")
    public Result<Long> command(@PathVariable Long id, @Valid @RequestBody CommandRequest req) {
        return Result.success(deviceCommandService.sendCommand(id, req));
    }

    /** 数据上报入口（后续被 MQTT 订阅器调用） */
    @PostMapping("/telemetry")
    public Result<Void> report(@Valid @RequestBody TelemetryReportRequest req) {
        telemetryService.report(req);
        return Result.success();
    }
}
