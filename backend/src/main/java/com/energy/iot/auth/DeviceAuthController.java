package com.energy.iot.auth;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.result.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 设备 API-Key 管理接口（M2.4，平台侧；EMQX 认证/授权回调见 {@link EmqxHookController}）。
 */
@RestController
@RequestMapping("/api/device-auth")
@RequiredArgsConstructor
public class DeviceAuthController {

    private final DeviceApiKeyService apiKeyService;

    /**
     * 设备直连 HTTP 上报认证入口（EMQX HTTP 认证回调同款逻辑）。
     * 匿名可达（设备侧无登录态），仅凭 API-Key。
     * <p>复审 R-01：入参携带设备 API-Key 明文（ak_），与遥测/EMQX 回调同属高频设备侧
     * 端点，必须豁免默认写审计——否则明文密钥持久化进 sys_operation_log.params。</p>
     */
    @com.energy.system.aop.NoAudit("设备高频认证端点，入参含 API-Key 明文，凭据不入审计（同遥测/EMQX 回调口径）")
    @org.springframework.web.bind.annotation.PostMapping("/verify")
    public Result<Map<String, Object>> verify(@org.springframework.web.bind.annotation.RequestBody Map<String, String> body) {
        String key = body.get("key");
        DeviceApiKey hit = apiKeyService.verify(key);
        if (hit == null) {
            return Result.success(Map.of("ok", false));
        }
        return Result.success(Map.of("ok", true, "deviceId", hit.getDeviceId(), "tenantId", hit.getTenantId()));
    }

    /** 列设备的 Key（仅元数据，不含哈希明文） */
    @GetMapping("/devices/{deviceId}/keys")
    public Result<List<DeviceApiKey>> listKeys(@PathVariable Long deviceId) {
        StpUtil.checkLogin();
        apiKeyService.assertDeviceOwned(deviceId);
        return Result.success(apiKeyService.listByDevice(deviceId));
    }

    /** 签发新 Key（管理员：拿到明文即可伪造设备上报） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/devices/{deviceId}/keys")
    public Result<Map<String, String>> issue(@PathVariable Long deviceId) {
        StpUtil.checkLogin();
        // 归属校验前置：跨租户签发 = 拿明文伪造他租户设备上报
        apiKeyService.assertDeviceOwned(deviceId);
        String plain = apiKeyService.issueForDevice(deviceId);
        return Result.success(Map.of("key", plain));
    }

    /** 吊销（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @DeleteMapping("/keys/{keyId}")
    public Result<Void> revoke(@PathVariable Long keyId) {
        StpUtil.checkLogin();
        apiKeyService.revoke(keyId);
        return Result.success();
    }

    /** 轮换：返回新明文，旧 Key 立即失效（管理员） */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/keys/{keyId}/rotate")
    public Result<Map<String, String>> rotate(@PathVariable Long keyId) {
        StpUtil.checkLogin();
        return Result.success(Map.of("key", apiKeyService.rotate(keyId)));
    }
}
