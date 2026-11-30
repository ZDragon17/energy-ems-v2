package com.energy.enterprise.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.result.Result;
import com.energy.enterprise.dto.DomainEventRequest;
import com.energy.enterprise.dto.DomainObjectRequest;
import com.energy.enterprise.dto.DomainRelationRequest;
import com.energy.enterprise.dto.DomainRelationUpdateRequest;
import com.energy.enterprise.dto.DomainRuleRequest;
import com.energy.enterprise.dto.DomainRuleUpdateRequest;
import com.energy.enterprise.entity.DomainEvent;
import com.energy.enterprise.entity.DomainObject;
import com.energy.enterprise.entity.DomainRelation;
import com.energy.enterprise.entity.DomainRule;
import com.energy.enterprise.entity.DomainTypeCatalog;
import com.energy.enterprise.service.DomainModelService;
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
 * 企业能源领域模型接口（/api/enterprise/** = enterprise 模块）。
 *
 * <p>领域对象/关系/规则/事件是业务主数据与审计证据，写操作限管理员；
 * 读操作登录即可，服务层按租户与站点可见性过滤。</p>
 */
@RestController
@RequestMapping("/api/enterprise")
@RequiredArgsConstructor
public class DomainModelController {

    private final DomainModelService domainModelService;

    @GetMapping("/catalog")
    public Result<List<DomainTypeCatalog>> catalog(@RequestParam(required = false) String domain,
                                                   @RequestParam(required = false) String kind) {
        return Result.success(domainModelService.catalog(domain, kind));
    }

    @GetMapping("/objects")
    public Result<Page<DomainObject>> objects(@RequestParam(required = false) String domain,
                                              @RequestParam(required = false) String objectType,
                                              @RequestParam(required = false) Long siteId,
                                              @RequestParam(defaultValue = "1") long page,
                                              @RequestParam(defaultValue = "20") long size) {
        return Result.success(domainModelService.pageObjects(domain, objectType, siteId, page, size));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/objects")
    public Result<DomainObject> createObject(@RequestBody DomainObjectRequest req) {
        return Result.success(domainModelService.createObject(req));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/objects/{id}")
    public Result<DomainObject> updateObject(@PathVariable Long id,
                                             @RequestBody DomainObjectRequest req,
                                             @RequestParam(required = false) Integer expectedVersion) {
        return Result.success(domainModelService.updateObject(id, req, expectedVersion));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/relations")
    public Result<DomainRelation> createRelation(@RequestBody DomainRelationRequest req) {
        return Result.success(domainModelService.createRelation(req));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/relations/{id}")
    public Result<DomainRelation> updateRelation(@PathVariable Long id,
                                                 @RequestBody DomainRelationUpdateRequest req) {
        return Result.success(domainModelService.updateRelation(id, req));
    }

    @GetMapping("/relations")
    public Result<List<DomainRelation>> relations(@RequestParam String domain,
                                                  @RequestParam Long objectId,
                                                  @RequestParam(defaultValue = "false") boolean inbound) {
        return Result.success(domainModelService.relations(domain, objectId, inbound));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/rules")
    public Result<DomainRule> createRule(@RequestBody DomainRuleRequest req) {
        return Result.success(domainModelService.createRule(req));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PutMapping("/rules/{id}")
    public Result<DomainRule> updateRule(@PathVariable Long id, @RequestBody DomainRuleUpdateRequest req) {
        return Result.success(domainModelService.updateRule(id, req));
    }

    @GetMapping("/rules/evaluate")
    public Result<List<Map<String, Object>>> evaluate(@RequestParam String domain,
                                                      @RequestParam String ruleType,
                                                      @RequestParam Long objectId) {
        return Result.success(domainModelService.evaluate(domain, ruleType, objectId));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/events")
    public Result<DomainEvent> recordEvent(@RequestBody DomainEventRequest req) {
        return Result.success(domainModelService.recordEvent(req));
    }
}
