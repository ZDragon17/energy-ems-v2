package com.energy.vpp.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import com.energy.vpp.dto.CorrectionPreviewRequest;
import com.energy.vpp.dto.CorrectionPreviewResult;
import com.energy.vpp.dto.CorrectionSubmitRequest;
import com.energy.vpp.entity.VppSettlement;
import com.energy.vpp.service.VppSettlementService;
import jakarta.validation.Valid;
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
 * VPP 结算接口。
 */
@RestController
@RequestMapping("/api/vpp/settlements")
@RequiredArgsConstructor
public class VppSettlementController {

    private final VppSettlementService vppSettlementService;

    /**
     * 发起结算。
     *
     * @param signingId 签约ID
     * @param period    结算周期 yyyy-MM，空则当月
     * @return 结算记录
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "VPP", action = "结算")
    @PostMapping("/{signingId}")
    public Result<VppSettlement> settle(@PathVariable Long signingId,
                                         @RequestParam(required = false) String period) {
        return Result.success(vppSettlementService.settle(signingId, period));
    }

    /**
     * 列表查询。
     *
     * @param signingId 签约ID
     * @return 结算记录
     */
    @GetMapping
    public Result<List<VppSettlement>> list(@RequestParam(required = false) Long signingId) {
        return Result.success(vppSettlementService.list(signingId));
    }

    /**
     * 结算更正预览：只读计算输入指纹与新旧差额，不写业务表。
     *
     * @param id  目标 current 结算ID
     * @param req 预览请求
     * @return 预览结果
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @com.energy.system.aop.NoAudit("只预览不落库")
    @PostMapping("/{id}/corrections/preview")
    public Result<CorrectionPreviewResult> previewCorrection(@PathVariable Long id,
                                                             @Valid @RequestBody CorrectionPreviewRequest req) {
        return Result.success(vppSettlementService.preview(id, req));
    }

    /**
     * 结算更正提交：同事务重校指纹/版本并生成新 current 版本。
     *
     * @param id  目标 current 结算ID
     * @param req 提交请求（预览 body + requestId/expectedVersion/inputFingerprint）
     * @return 新 current 版本
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "VPP", action = "结算更正")
    @PostMapping("/{id}/corrections")
    public Result<VppSettlement> correct(@PathVariable Long id,
                                         @Valid @RequestBody CorrectionSubmitRequest req) {
        return Result.success(vppSettlementService.correct(id, req));
    }

    /**
     * 查询同签约同周期的全部历史版本（权限经 signing→site 校验）。
     *
     * @param id 任意一个版本ID
     * @return 版本列表（billVersion 降序）
     */
    @GetMapping("/{id}/versions")
    public Result<List<VppSettlement>> versions(@PathVariable Long id) {
        return Result.success(vppSettlementService.versions(id));
    }
}
