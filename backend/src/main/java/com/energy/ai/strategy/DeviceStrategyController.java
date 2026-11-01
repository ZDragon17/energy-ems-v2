package com.energy.ai.strategy;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 设备策略下发接口（前端策略面板）。
 *
 * <p>挂在 ai 策略域而非 device 域：下发动作的本体是站点级 dispatch_strategy
 * 的全量发布，设备仅用于定位站点。路径与前端约定 PUT /api/devices/strategy 一致。</p>
 */
@RestController
@RequestMapping("/api/devices/strategy")
@RequiredArgsConstructor
public class DeviceStrategyController {

    private final StrategyService strategyService;

    /**
     * 下发运行模式：落 dispatch_strategy 并激活（同站旧 active 退位）。
     *
     * @param req 设备ID + 模式
     * @return 全量发布后的策略版本
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping
    public Result<DispatchStrategy> dispatch(@Valid @RequestBody StrategyDispatchRequest req) {
        return Result.success(strategyService.dispatch(req.getDeviceId(), req.getMode()));
    }
}
