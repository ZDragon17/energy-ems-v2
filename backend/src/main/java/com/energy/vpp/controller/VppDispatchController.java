package com.energy.vpp.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import com.energy.vpp.dto.DispatchRequest;
import com.energy.vpp.entity.VppDispatch;
import com.energy.vpp.service.VppDispatchService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * VPP 调度接口。
 */
@RestController
@RequestMapping("/api/vpp/dispatches")
@RequiredArgsConstructor
public class VppDispatchController {

    private final VppDispatchService vppDispatchService;

    /**
     * 录入调度。
     *
     * @param req 请求
     * @return 记录
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "VPP", action = "录入调度")
    @PostMapping
    public Result<VppDispatch> create(@Valid @RequestBody DispatchRequest req) {
        return Result.success(vppDispatchService.create(req));
    }

    /**
     * 列表。
     *
     * @param signingId 签约ID
     * @return 记录列表
     */
    @GetMapping
    public Result<List<VppDispatch>> list(@RequestParam(required = false) Long signingId) {
        return Result.success(vppDispatchService.list(signingId));
    }
}
