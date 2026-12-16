package com.energy.device.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.device.dto.CommandLogView;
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

    private final com.energy.device.service.DeviceTelemetryQueryService deviceTelemetryQueryService;
    private final DeviceInstanceService deviceInstanceService;
    private final TelemetryService telemetryService;
    private final DeviceCommandService deviceCommandService;
    private final com.energy.device.mapper.ProductTemplateMapper productTemplateMapper;

    /** 列表（按站点/产品/状态过滤） */
    @GetMapping
    public Result<List<DeviceInstance>> list(@RequestParam(required = false) Long siteId,
                                            @RequestParam(required = false) Long productId,
                                            @RequestParam(required = false) String status) {
        return Result.success(deviceInstanceService.list(siteId, productId, status));
    }

    /**
     * 导出设备台账（xlsx）：与列表同筛选口径（站点/产品/状态）。
     * 产品维度（名称/厂商/型号）由 product_template 反查补齐。
     */
    @GetMapping("/export")
    public void export(@RequestParam(required = false) Long siteId,
                       @RequestParam(required = false) Long productId,
                       @RequestParam(required = false) String status,
                       jakarta.servlet.http.HttpServletResponse response) {
        List<DeviceInstance> devices = deviceInstanceService.list(siteId, productId, status);
        Map<Long, com.energy.device.entity.ProductTemplate> products =
                productTemplateMapper.selectList(null).stream()
                        .collect(java.util.stream.Collectors.toMap(
                                com.energy.device.entity.ProductTemplate::getId, p -> p));
        List<List<String>> head = List.of(
                List.of("SN"), List.of("名称"), List.of("产品"), List.of("厂商"), List.of("型号"),
                List.of("状态"), List.of("协议"), List.of("最后心跳"));
        List<List<Object>> body = new java.util.ArrayList<>();
        for (DeviceInstance d : devices) {
            var p = products.get(d.getProductId());
            body.add(java.util.List.of(
                    d.getSn(),
                    d.getName() == null ? "" : d.getName(),
                    p == null || p.getName() == null ? "" : p.getName(),
                    p == null || p.getManufacturer() == null ? "" : p.getManufacturer(),
                    p == null || p.getModel() == null ? "" : p.getModel(),
                    d.getStatus() == null ? "" : d.getStatus(),
                    d.getProtocol() == null ? "" : d.getProtocol(),
                    d.getLastHeartbeat() == null ? "" : d.getLastHeartbeat().toString()));
        }
        com.energy.common.excel.ExcelExport.write(response, "设备台账", "设备台账", head, body);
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

    /**
     * 遥测历史（设备详情曲线）：按指标分组的分桶序列。
     * hours 默认 24（1~72）；bucketSeconds 空=按窗口自适应（短窗口 5 分钟 / 24 小时 1 小时 / 更长 3 小时）。
     * 可见性随 {@code deviceInstanceService.getById}（越权 403/404）。
     */
    @GetMapping("/{id}/telemetry")
    public Result<com.energy.device.dto.DeviceTelemetryHistory> telemetry(
            @PathVariable Long id,
            @RequestParam(required = false) Integer hours,
            @RequestParam(required = false) Integer bucketSeconds) {
        return Result.success(deviceTelemetryQueryService.query(id, hours, bucketSeconds));
    }

    /** 远程下发命令（管理员：物理控制面，任意用户可触发即实体设备风险） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/{id}/command")
    public Result<Long> command(@PathVariable Long id, @Valid @RequestBody CommandRequest req) {
        return Result.success(deviceCommandService.sendCommand(id, req));
    }

    /**
     * 查询命令执行结果（V60 ACK 闭环的读侧，R67 实测补齐：
     * 服务层 queryCommand 早已实现但无 REST 端点——「执行结果以 device_command_log 为准」无兑现路径）。
     *
     * @param id       设备ID
     * @param commandId 命令日志ID（下发接口返回的 Long）
     * @return 结果视图（result=pending/success/failed + ackTime/errorCode/errorMessage）
     */
    @GetMapping("/{id}/commands/{commandId}")
    public Result<CommandLogView> commandResult(@PathVariable Long id, @PathVariable Long commandId) {
        return Result.success(deviceCommandService.queryCommand(id, commandId));
    }

    /**
     * 数据上报入口（HTTP 直连：设备凭 API-Key 认证，非用户登录态；
     * MQTT 订阅路径不经此端点）。
     */
    @com.energy.system.aop.NoAudit("设备高频遥测上报，量大且已有 API-Key 鉴权")
    @PostMapping("/telemetry")
    public Result<Void> report(@org.springframework.web.bind.annotation.RequestHeader(
                                       value = org.springframework.http.HttpHeaders.AUTHORIZATION,
                                       required = false) String authorization,
                               @Valid @RequestBody TelemetryReportRequest req) {
        telemetryService.report(req, bearerKey(authorization));
        return Result.success();
    }

    /** 提取 Bearer 密钥（设备 API-Key 直传，非 Sa-Token 会话） */
    private String bearerKey(String authorization) {
        if (authorization != null && authorization.startsWith("Bearer ")) {
            return authorization.substring("Bearer ".length());
        }
        return null;
    }
}
