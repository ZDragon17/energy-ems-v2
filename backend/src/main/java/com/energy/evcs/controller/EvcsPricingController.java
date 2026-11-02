package com.energy.evcs.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.context.TenantContext;
import com.energy.common.result.Result;
import com.energy.evcs.dto.EvcsPricingRequest;
import com.energy.evcs.dto.EvcsPricingVO;
import com.energy.evcs.entity.EvcsPricing;
import com.energy.evcs.service.EvcsPricingService;
import com.energy.system.aop.OpLog;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 站点充电定价接口。
 *
 * <p>单价直接决定充电收益金额，写接口仅限管理员；读接口对登录用户开放，但同样要过站点可见性守卫。</p>
 */
@RestController
@RequestMapping("/api/evcs/pricing")
@RequiredArgsConstructor
public class EvcsPricingController {

    private final EvcsPricingService pricingService;

    /**
     * 查询站点当前生效定价。
     *
     * @param siteId 站点ID
     * @return 定价；未配置时 data 为 null
     */
    @GetMapping
    public Result<EvcsPricingVO> get(@RequestParam Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        return Result.success(toVO(pricingService.getActive(siteId)));
    }

    /**
     * 设置站点充电定价（改价=失效旧行+插入新行）。
     *
     * @param req 站点与单价
     * @return 设置后的当前定价
     */
    @OpLog(module = "站点管理", action = "设置充电定价")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping
    public Result<EvcsPricingVO> set(@Valid @RequestBody EvcsPricingRequest req) {
        TenantContext.assertSiteVisible(req.getSiteId());
        return Result.success(toVO(pricingService.setPrice(
                req.getSiteId(), req.getEnergyPrice(), req.getServicePrice())));
    }

    private static EvcsPricingVO toVO(EvcsPricing row) {
        if (row == null) {
            return null;
        }
        EvcsPricingVO vo = new EvcsPricingVO();
        vo.setSiteId(row.getSiteId());
        vo.setEnergyPrice(row.getEnergyPrice());
        vo.setServicePrice(row.getServicePrice());
        vo.setEffectiveDate(row.getEffectiveDate());
        return vo;
    }
}
