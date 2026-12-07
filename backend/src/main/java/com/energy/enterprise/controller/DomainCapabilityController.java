package com.energy.enterprise.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.enterprise.dto.DomainCapabilityRequests;
import com.energy.enterprise.engine.InterlockEngine;
import com.energy.enterprise.entity.DataQualityFinding;
import com.energy.enterprise.entity.GlAccount;
import com.energy.enterprise.entity.GlAccountingPeriod;
import com.energy.enterprise.entity.GlEntry;
import com.energy.enterprise.entity.IntegrationSyncJob;
import com.energy.enterprise.entity.MarketClearingResult;
import com.energy.enterprise.entity.OtaDownloadSession;
import com.energy.enterprise.service.AiPlatformService;
import com.energy.enterprise.service.ControlInterlockService;
import com.energy.enterprise.service.DataQualityService;
import com.energy.enterprise.service.EnergyBalanceService;
import com.energy.enterprise.service.FinanceLedgerService;
import com.energy.enterprise.service.IntegrationSyncService;
import com.energy.enterprise.service.MarketClearingService;
import com.energy.enterprise.service.OtaDownloadService;
import lombok.RequiredArgsConstructor;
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
 * 领域能力引擎接口（/api/enterprise/** 下的能力面）。
 *
 * <p>写操作限 SUPER_ADMIN/admin 角色；服务层再按租户与站点归属校验。
 * 各能力与 V96 的对象/关系/规则/事件模型共用同一套权限与隔离口径。</p>
 */
@RestController
@RequestMapping("/api/enterprise")
@RequiredArgsConstructor
public class DomainCapabilityController {

    private final MarketClearingService marketService;
    private final FinanceLedgerService financeService;
    private final ControlInterlockService controlService;
    private final OtaDownloadService otaService;
    private final DataQualityService dataQualityService;
    private final EnergyBalanceService energyService;
    private final AiPlatformService aiService;
    private final IntegrationSyncService integrationService;

    // ---- 市场清算 ----

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/market/clearings")
    public Result<MarketClearingResult> clearMarket(
            @RequestBody DomainCapabilityRequests.MarketClearing request) {
        return Result.success(marketService.clear(request));
    }

    @GetMapping("/market/clearings")
    public Result<List<MarketClearingResult>> listMarket(
            @RequestParam Long siteId,
            @RequestParam String period) {
        return Result.success(marketService.list(siteId, period));
    }

    // ---- 总账 ----

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/finance/accounts")
    public Result<GlAccount> createAccount(
            @RequestBody DomainCapabilityRequests.GlAccountRequest request) {
        return Result.success(financeService.createAccount(request));
    }

    @GetMapping("/finance/accounts")
    public Result<List<GlAccount>> listAccounts(
            @RequestParam(required = false) Long siteId,
            @RequestParam(defaultValue = "1") long page,
            @RequestParam(defaultValue = "100") long size) {
        return Result.success(financeService.listAccounts(siteId, page, size));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/finance/periods")
    public Result<GlAccountingPeriod> openPeriod(
            @RequestParam Long siteId,
            @RequestParam String period) {
        return Result.success(financeService.openPeriod(siteId, period));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/finance/periods/close")
    public Result<GlAccountingPeriod> closePeriod(
            @RequestParam Long siteId,
            @RequestParam String period) {
        return Result.success(financeService.closePeriod(siteId, period));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/finance/entries")
    public Result<List<GlEntry>> postEntry(
            @RequestBody DomainCapabilityRequests.GlPosting request) {
        return Result.success(financeService.post(request));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/finance/entries/reversal")
    public Result<List<GlEntry>> reverseEntry(
            @RequestBody DomainCapabilityRequests.GlReversal request) {
        return Result.success(financeService.reverse(request));
    }

    @GetMapping("/finance/entries")
    public Result<List<GlEntry>> listEntries(
            @RequestParam Long siteId,
            @RequestParam String period) {
        return Result.success(financeService.listEntries(siteId, period));
    }

    // ---- 控制联锁 ----

    @GetMapping("/control/interlock/check")
    public Result<InterlockEngine.InterlockResult> checkInterlock(
            @RequestParam Long siteId,
            @RequestParam(required = false) Long deviceId) {
        Map<String, Object> context = controlService.buildContext(siteId, deviceId, null);
        return Result.success(controlService.check(siteId, context));
    }

    // ---- OTA ----

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/ota/sessions")
    public Result<OtaDownloadSession> planOta(
            @RequestBody DomainCapabilityRequests.OtaPlan request) {
        return Result.success(otaService.plan(request));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/ota/sessions/{id}/chunks")
    public Result<OtaDownloadSession> acceptOtaChunk(
            @PathVariable Long id,
            @RequestBody DomainCapabilityRequests.OtaChunk request) {
        return Result.success(otaService.acceptChunk(withChunkId(id, request)));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/ota/sessions/{id}/verify")
    public Result<OtaDownloadSession> verifyOta(
            @PathVariable Long id,
            @RequestBody DomainCapabilityRequests.OtaVerify request) {
        return Result.success(otaService.verify(withVerifyId(id, request)));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/ota/sessions/{id}/complete")
    public Result<OtaDownloadSession> completeOta(@PathVariable Long id) {
        return Result.success(otaService.complete(id));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/ota/sessions/{id}/rollback")
    public Result<OtaDownloadSession> rollbackOta(
            @PathVariable Long id,
            @RequestBody DomainCapabilityRequests.OtaRollback request) {
        return Result.success(otaService.decideRollback(withRollbackId(id, request)));
    }

    @GetMapping("/ota/sessions")
    public Result<List<OtaDownloadSession>> listOta(
            @RequestParam Long siteId,
            @RequestParam String sn) {
        return Result.success(otaService.listByDevice(siteId, sn));
    }

    @GetMapping("/ota/sessions/{id}/resume")
    public Result<Map<String, Object>> resumeOta(@PathVariable Long id) {
        return Result.success(Map.of("resumeOffset", otaService.resumeOffset(id)));
    }

    // ---- 数据质量 ----

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/data-quality/findings")
    public Result<DataQualityFinding> detectQuality(
            @RequestBody DomainCapabilityRequests.DataQualityDetect request) {
        return Result.success(dataQualityService.detect(request));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/data-quality/findings/{id}/resolve")
    public Result<DataQualityFinding> resolveFinding(
            @PathVariable Long id,
            @RequestParam String status,
            @RequestParam(required = false) String resolution) {
        return Result.success(dataQualityService.resolve(id, status, resolution));
    }

    @GetMapping("/data-quality/findings")
    public Result<List<DataQualityFinding>> listFindings(@RequestParam Long siteId) {
        return Result.success(dataQualityService.listOpen(siteId));
    }

    // ---- 多能源 ----

    @PostMapping("/energy/balance")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    public Result<Map<String, Object>> computeEnergy(
            @RequestBody DomainCapabilityRequests.EnergyBalance request) {
        return Result.success(energyService.compute(request));
    }

    // ---- AI 平台 ----

    @GetMapping("/ai/features/version")
    public Result<Map<String, Object>> nextFeatureVersion(
            @RequestParam Long siteId,
            @RequestParam String featureCode) {
        return Result.success(aiService.nextFeatureVersion(siteId, featureCode));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/ai/training/transition")
    public Result<Map<String, Object>> transitionTraining(
            @RequestBody DomainCapabilityRequests.AiTrainingTransition request) {
        return Result.success(aiService.transitionTraining(request));
    }

    @PostMapping("/ai/experiments/assign")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    public Result<Map<String, Object>> assignExperiment(
            @RequestBody DomainCapabilityRequests.AiExperiment request) {
        return Result.success(aiService.assignExperiment(request));
    }

    @PostMapping("/ai/models/drift")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    public Result<Map<String, Object>> monitorDrift(
            @RequestBody DomainCapabilityRequests.AiDrift request) {
        return Result.success(aiService.monitorDrift(request));
    }

    // ---- 外部系统 ----

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/integration/jobs")
    public Result<IntegrationSyncJob> createSyncJob(
            @RequestBody DomainCapabilityRequests.IntegrationSync request) {
        return Result.success(integrationService.createJob(request));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/integration/jobs/{id}/complete")
    public Result<IntegrationSyncJob> completeSyncJob(
            @PathVariable Long id,
            @RequestParam boolean success,
            @RequestParam(required = false) String responsePayload,
            @RequestParam(defaultValue = "200") int httpStatus,
            @RequestParam(defaultValue = "false") boolean networkError) {
        return Result.success(integrationService.completeJob(id, success, responsePayload,
                httpStatus, networkError));
    }

    @GetMapping("/integration/jobs")
    public Result<List<IntegrationSyncJob>> listSyncJobs(
            @RequestParam Long siteId,
            @RequestParam(required = false) String systemCode) {
        return Result.success(integrationService.listJobs(siteId, systemCode));
    }

    @PostMapping("/integration/callbacks/verify")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    public Result<Map<String, Object>> verifyCallback(
            @RequestBody DomainCapabilityRequests.IntegrationCallback request) {
        return Result.success(integrationService.verifyCallback(request));
    }

    private static DomainCapabilityRequests.OtaChunk withChunkId(
            Long id, DomainCapabilityRequests.OtaChunk request) {
        DomainCapabilityRequests.OtaChunk chunk = new DomainCapabilityRequests.OtaChunk();
        chunk.setSessionId(id);
        chunk.setOffset(request.getOffset());
        chunk.setLength(request.getLength());
        return chunk;
    }

    private static DomainCapabilityRequests.OtaVerify withVerifyId(
            Long id, DomainCapabilityRequests.OtaVerify request) {
        DomainCapabilityRequests.OtaVerify verify = new DomainCapabilityRequests.OtaVerify();
        verify.setSessionId(id);
        verify.setComputedSha256(request.getComputedSha256());
        return verify;
    }

    private static DomainCapabilityRequests.OtaRollback withRollbackId(
            Long id, DomainCapabilityRequests.OtaRollback request) {
        DomainCapabilityRequests.OtaRollback rollback = new DomainCapabilityRequests.OtaRollback();
        rollback.setSessionId(id);
        rollback.setSuccessRate(request.getSuccessRate());
        rollback.setLatencyPenaltyMs(request.getLatencyPenaltyMs());
        rollback.setMinSuccessRate(request.getMinSuccessRate());
        rollback.setMaxLatencyPenaltyMs(request.getMaxLatencyPenaltyMs());
        return rollback;
    }
}
