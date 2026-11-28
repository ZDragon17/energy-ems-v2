package com.energy.ocpp;

import cn.dev33.satoken.annotation.SaCheckRole;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.result.Result;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.service.DeviceInstanceService;
import com.energy.iot.auth.DeviceApiKeyService;
import com.energy.ocpp.entity.OcppChargePoint;
import com.energy.ocpp.entity.OcppMessageReceipt;
import com.energy.ocpp.entity.OcppTransaction;
import com.energy.ocpp.mapper.OcppChargePointMapper;
import com.energy.ocpp.mapper.OcppMessageReceiptMapper;
import com.energy.ocpp.mapper.OcppTransactionMapper;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OCPP 管理 API：绑定 / 桩列表 / Key 管理 / 回执与事务查询。
 *
 * <p>全部仅平台超管（SUPER_ADMIN）守卫：V93 菜单 /admin/ocpp 只绑 role_id=1，
 * 平台面对非超管一律剔除 /admin/ 前缀，收敛后「可见菜单 = 可调用 API = 平台超管」一致（复审 M-11）。
 * 明文 Key 只在签发/轮换响应中出现一次，回执 payload 只展示摘要。</p>
 */
@RestController
@RequestMapping("/api/ocpp")
@SaCheckRole("SUPER_ADMIN")
@RequiredArgsConstructor
public class OcppAdminController {

    private final OcppDeviceBindingService bindingService;
    private final OcppChargePointMapper chargePointMapper;
    private final OcppMessageReceiptMapper receiptMapper;
    private final OcppTransactionMapper transactionMapper;
    private final DeviceInstanceService deviceInstanceService;
    private final DeviceApiKeyService apiKeyService;
    private final OcppSessionRegistry registry;

    /** 绑定请求。 */
    @Data
    public static class BindRequest {
        private String chargePointId;
        private Long deviceId;
    }

    /** 桩列表（含在线状态、绑定设备、会话数）。 */
    @GetMapping("/charge-points")
    public Result<Map<String, Object>> page(@RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int size,
                                            @RequestParam(required = false) String keyword) {
        List<OcppChargePoint> points = bindingService.page(page, size, keyword);
        List<Map<String, Object>> records = new ArrayList<>();
        for (OcppChargePoint cp : points) {
            DeviceInstance device = deviceInstanceService.getById(cp.getDeviceId());
            TenantContext.requireSiteVisible(cp.getSiteId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", cp.getId());
            row.put("chargePointId", cp.getChargePointId());
            row.put("deviceId", cp.getDeviceId());
            row.put("sn", device == null ? "" : device.getSn());
            row.put("siteId", cp.getSiteId());
            row.put("online", registry.isOnline(cp.getChargePointId()));
            row.put("bootStatus", cp.getBootStatus());
            row.put("firmwareVersion", cp.getFirmwareVersion());
            row.put("heartbeatAt", cp.getHeartbeatAt());
            row.put("sessions", activeSessions(cp.getChargePointId()));
            records.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("records", records);
        result.put("total", bindingService.count(keyword));
        return Result.success(result);
    }

    /** 绑定桩（预注册，禁止 Boot 自动绑定）。 */
    @PostMapping("/charge-points")
    public Result<Void> bind(@RequestBody BindRequest req) {
        if (req == null || req.getDeviceId() == null) {
            throw new BusinessException(400, "chargePointId 与 deviceId 必填");
        }
        bindingService.bind(req.getChargePointId(), req.getDeviceId());
        return Result.success();
    }

    /** 解绑桩。 */
    @DeleteMapping("/charge-points/{cpId}")
    public Result<Void> unbind(@PathVariable String cpId) {
        requireChargePoint(cpId);
        bindingService.unbind(cpId);
        return Result.success();
    }

    /** 设备 Key 列表（只元数据，哈希由实体 @JsonIgnore 隐去）。 */
    @GetMapping("/charge-points/{cpId}/keys")
    public Result<List<?>> listKeys(@PathVariable String cpId) {
        return Result.success(apiKeyService.listByDevice(requireChargePoint(cpId).getDeviceId()));
    }

    /** 签发 Key：明文仅本次返回，前端不缓存。 */
    @PostMapping("/charge-points/{cpId}/keys")
    public Result<Map<String, String>> issueKey(@PathVariable String cpId) {
        return Result.success(Map.of("key", apiKeyService.issueForDevice(requireChargePoint(cpId).getDeviceId())));
    }

    /** 吊销 Key。 */
    @DeleteMapping("/keys/{keyId}")
    public Result<Void> revokeKey(@PathVariable Long keyId) {
        apiKeyService.revoke(keyId);
        return Result.success();
    }

    /** 轮换 Key：旧 Key 立即失效，明文仅本次返回。 */
    @PostMapping("/keys/{keyId}/rotate")
    public Result<Map<String, String>> rotateKey(@PathVariable Long keyId) {
        return Result.success(Map.of("key", apiKeyService.rotate(keyId)));
    }

    /** 幂等回执（payload 只展示摘要，不回显原始响应体）。 */
    @GetMapping("/charge-points/{cpId}/receipts")
    public Result<List<Map<String, Object>>> receipts(@PathVariable String cpId,
                                                      @RequestParam(defaultValue = "50") int limit) {
        requireChargePoint(cpId);
        List<OcppMessageReceipt> rows = receiptMapper.selectList(
                new LambdaQueryWrapper<OcppMessageReceipt>()
                        .eq(OcppMessageReceipt::getChargePointId, cpId)
                        .orderByDesc(OcppMessageReceipt::getCreateTime)
                        .last("LIMIT " + Math.min(200, Math.max(1, limit))));
        List<Map<String, Object>> out = new ArrayList<>();
        for (OcppMessageReceipt receipt : rows) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", receipt.getId());
            row.put("messageId", receipt.getMessageId());
            row.put("action", receipt.getAction());
            row.put("responseDigest", OcppLogSanitizer.digest(receipt.getResponseJson()));
            row.put("completed", receipt.getResponseJson() != null && !receipt.getResponseJson().isBlank());
            row.put("createTime", receipt.getCreateTime());
            out.add(row);
        }
        return Result.success(out);
    }

    /** 事务列表（事务权威表，与 charge_session 并存）。 */
    @GetMapping("/charge-points/{cpId}/transactions")
    public Result<List<OcppTransaction>> transactions(@PathVariable String cpId,
                                                      @RequestParam(defaultValue = "50") int limit) {
        requireChargePoint(cpId);
        return Result.success(transactionMapper.selectList(
                new LambdaQueryWrapper<OcppTransaction>()
                        .eq(OcppTransaction::getChargePointId, cpId)
                        .orderByDesc(OcppTransaction::getStartedAt)
                        .last("LIMIT " + Math.min(200, Math.max(1, limit)))));
    }

    /** 桩存在性 + 站点严格守卫。 */
    private OcppChargePoint requireChargePoint(String cpId) {
        OcppChargePoint cp = chargePointMapper.selectOne(
                new LambdaQueryWrapper<OcppChargePoint>().eq(OcppChargePoint::getChargePointId, cpId));
        if (cp == null) {
            throw new BusinessException(404, "充电桩未绑定: " + cpId);
        }
        TenantContext.requireSiteVisible(cp.getSiteId());
        return cp;
    }

    /** 活跃事务数（Started/Updated）。 */
    private long activeSessions(String cpId) {
        Long count = transactionMapper.selectCount(new LambdaQueryWrapper<OcppTransaction>()
                .eq(OcppTransaction::getChargePointId, cpId)
                .in(OcppTransaction::getStatus, "Started", "Updated"));
        return count == null ? 0L : count;
    }
}
