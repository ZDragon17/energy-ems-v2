package com.energy.vpp.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.vpp.entity.VppSettlement;
import com.energy.vpp.service.VppSettlementService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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
}
