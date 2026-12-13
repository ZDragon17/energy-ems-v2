package com.energy.vpp.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import com.energy.vpp.dto.SigningRequest;
import com.energy.vpp.entity.VppSigning;
import com.energy.vpp.service.VppSigningService;
import com.energy.vpp.dto.TerminateRequest;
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

/**
 * VPP 签约接口。
 */
@RestController
@RequestMapping("/api/vpp/signings")
@RequiredArgsConstructor
public class VppSigningController {

    private final VppSigningService vppSigningService;

    /**
     * 列表。
     *
     * @param siteId 站点ID
     * @return 签约列表
     */
    @GetMapping
    public Result<List<VppSigning>> list(@RequestParam(required = false) Long siteId) {
        return Result.success(vppSigningService.list(siteId));
    }

    /**
     * 创建。
     *
     * @param req 请求
     * @return 签约
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "VPP", action = "新建签约")
    @PostMapping
    public Result<VppSigning> create(@Valid @RequestBody SigningRequest req) {
        return Result.success(vppSigningService.create(req));
    }

    /**
     * 更新。
     *
     * @param id  签约ID
     * @param req 请求
     * @return 签约
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "VPP", action = "更新签约")
    @PutMapping("/{id}")
    public Result<VppSigning> update(@PathVariable Long id, @Valid @RequestBody SigningRequest req) {
        return Result.success(vppSigningService.update(id, req));
    }

    /**
     * 解约：登记生效日期（自该日 00:00 起无效，最后有效日为其前一天）。
     *
     * @param id  签约ID
     * @param req 解约请求（生效日 + 原因）
     * @return 更新后的签约
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "VPP", action = "解约签约")
    @PostMapping("/{id}/terminate")
    public Result<VppSigning> terminate(@PathVariable Long id,
                                        @Valid @RequestBody TerminateRequest req) {
        return Result.success(vppSigningService.terminate(id, req.getEffectiveDate(), req.getReason()));
    }

    /**
     * 删除。
     *
     * @param id 签约ID
     * @return 成功
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "VPP", action = "删除签约")
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        vppSigningService.delete(id);
        return Result.success();
    }
}
