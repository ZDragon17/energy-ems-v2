package com.energy.alert.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.alert.dto.SilenceRequest;
import com.energy.alert.service.AlertSilenceService;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 告警静默接口。
 */
@RestController
@RequestMapping("/api/alert/silence")
@RequiredArgsConstructor
public class AlertSilenceController {

    private final AlertSilenceService alertSilenceService;

    /**
     * 开启静默。
     *
     * @param req {ruleId, minutes}
     * @return 成功
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "告警", action = "开启静默")
    @PostMapping
    public Result<Void> silence(@RequestBody SilenceRequest req) {
        alertSilenceService.silence(req.getRuleId(), req.getMinutes() == null ? 0 : req.getMinutes());
        return Result.success();
    }

    /**
     * 列出当前静默中的规则ID。
     *
     * @return 规则ID列表
     */
    @GetMapping("/active")
    public Result<List<Long>> active() {
        return Result.success(alertSilenceService.listActive());
    }

    /**
     * 提前解除静默（管理员）：值班员误设静默后不必等 TTL 到期。
     *
     * @param ruleId 规则ID
     * @return 成功
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "告警", action = "解除静默")
    @PostMapping("/{ruleId}/clear")
    public Result<Void> clear(@PathVariable Long ruleId) {
        alertSilenceService.clear(ruleId);
        return Result.success();
    }
}
