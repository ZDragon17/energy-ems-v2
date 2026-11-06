package com.energy.ai.strategy;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.service.DeviceInstanceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 设备策略接口（前端策略面板）：下发 + 当前策略回显 + 离线评估历史。
 *
 * <p>挂在 ai 策略域而非 device 域：下发动作的本体是站点级 dispatch_strategy
 * 的全量发布，设备仅用于定位站点。路径与前端约定一致：
 * PUT /api/devices/strategy（下发）、GET /api/devices/{deviceId}/strategy（回显）。</p>
 */
@RestController
@RequiredArgsConstructor
public class DeviceStrategyController {

    private final StrategyService strategyService;
    private final DeviceInstanceService deviceInstanceService;

    /**
     * 下发运行模式：落 dispatch_strategy 并激活（同站旧 active 退位）。
     *
     * @param req 设备ID + 模式编码（strategy_mode.code，未知/停用拒绝）
     * @return 全量发布后的策略版本
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/api/devices/strategy")
    public Result<DispatchStrategy> dispatch(@Valid @RequestBody StrategyDispatchRequest req) {
        return Result.success(strategyService.dispatch(req.getDeviceId(), req.getMode()));
    }

    /**
     * 设备当前生效策略（站点级 active 版本）。
     *
     * @param deviceId 设备ID
     * @return {mode, modeName, versionNo, status, canaryPct, updateTime}；站点未下发返回 null 数据体
     */
    @GetMapping("/api/devices/{deviceId}/strategy")
    public Result<Map<String, Object>> current(@PathVariable Long deviceId) {
        return Result.success(strategyService.currentForDevice(deviceId));
    }

    /**
     * 站点离线评估历史（AI 闭环收益报告：基线/策略套利与提升比例，按创建时间倒序）。
     *
     * @param deviceId 设备ID（定位站点）
     * @param limit    返回条数上限（默认 10，上限 100）
     * @return 评估记录列表（含 improvementPct/detailJson 口径说明）
     */
    @GetMapping("/api/devices/{deviceId}/strategy/evaluations")
    public Result<java.util.List<StrategyEvaluation>> evaluations(@PathVariable Long deviceId,
                                                                  @RequestParam(defaultValue = "10") int limit) {
        DeviceInstance device = deviceInstanceService.getById(deviceId);
        if (device == null) {
            return Result.success(java.util.List.of());
        }
        return Result.success(strategyService.evaluateHistory(device.getSiteId(), limit));
    }
}
