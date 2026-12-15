package com.energy.site.controller;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.result.Result;
import com.energy.site.dto.SiteSaveReq;
import com.energy.site.dto.SiteVO;
import com.energy.site.service.ISiteService;
import com.energy.system.aop.OpLog;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import org.springframework.web.bind.annotation.RestController;

/**
 * 站点接口：分页查询（自动按当前用户做数据隔离）/ 增 / 改 / 删。
 *
 * <p>写操作仅限管理员；查询对所有登录用户开放（服务层按可见站点过滤）。</p>
 */
@RestController
@RequestMapping("/api/sites")
public class SiteController {

    private final ISiteService siteService;

    /**
     * 构造注入站点服务。
     *
     * @param siteService 站点服务
     */
    public SiteController(ISiteService siteService) {
        this.siteService = siteService;
    }

    /**
     * 分页查询当前用户可见的站点。
     *
     * @param pageNum  页码
     * @param pageSize 每页条数
     * @param name     站点名称模糊，可空
     * @param type     站点类型精确（factory/evcs/home），可空
     * @param tenantId 租户过滤，可空（仅平台超管生效：从平台概览按客户下钻）
     * @return 分页站点
     */
    @GetMapping
    public Result<Page<SiteVO>> page(@RequestParam(defaultValue = "1") int pageNum,
                                    @RequestParam(defaultValue = "10") int pageSize,
                                    @RequestParam(required = false) String name,
                                    @RequestParam(required = false) String type,
                                    @RequestParam(required = false) Long tenantId) {
        Long userId = StpUtil.getLoginIdAsLong();
        return Result.success(siteService.pageVisibleSites(userId, pageNum, pageSize, name, type, tenantId));
    }

    @GetMapping("/{id}")
    public Result<SiteVO> detail(@PathVariable Long id) {
        return Result.success(siteService.getVisibleSite(id));
    }

    /**
     * 新增站点。
     *
     * @param req 站点信息
     * @return 新站点 ID（调用方据此直接跳转/引导，无需再查列表）
     */
    @OpLog(module = "站点管理", action = "新增站点")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping
    public Result<Long> create(@Valid @RequestBody SiteSaveReq req) {
        return Result.success(siteService.saveSite(req));
    }

    /**
     * 修改站点。
     *
     * @param id  站点ID
     * @param req 站点信息
     * @return 无数据
     */
    @OpLog(module = "站点管理", action = "修改站点")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id, @Valid @RequestBody SiteSaveReq req) {
        req.setId(id);
        siteService.saveSite(req);
        return Result.success();
    }

    /**
     * 删除站点（逻辑删除）。
     *
     * @param id 站点ID
     * @return 无数据
     */
    @OpLog(module = "站点管理", action = "删除站点")
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        siteService.deleteSite(id);
        return Result.success();
    }
}
