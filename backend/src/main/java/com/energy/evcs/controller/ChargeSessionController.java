package com.energy.evcs.controller;

import com.energy.common.result.Result;
import com.energy.evcs.service.ChargeSessionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 充电会话接口：一次充电的全生命周期（开始/结束/电量/费用）。
 *
 * <p>登录即可查（租户隔离：只见本租户会话）——会话数据与桩监控页同源，
 * 是遥测数据的业务化视图。</p>
 */
@RestController
@RequestMapping("/api/evcs/sessions")
@RequiredArgsConstructor
public class ChargeSessionController {

    private final ChargeSessionService sessionService;

    /** 分页查询充电会话（charging 在前、finished 在后，组内按开始时间倒序）。 */
    @GetMapping
    public Result<Map<String, Object>> page(@RequestParam(required = false) Long siteId,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(defaultValue = "1") long page,
                                            @RequestParam(defaultValue = "20") long size) {
        return Result.success(sessionService.page(siteId, status, page, size));
    }
}
