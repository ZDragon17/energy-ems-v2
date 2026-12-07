package com.energy.enterprise.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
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
import com.energy.enterprise.mapper.DomainEventMapper;
import com.energy.enterprise.mapper.DomainObjectMapper;
import com.energy.enterprise.mapper.DomainRelationMapper;
import com.energy.enterprise.mapper.DomainRuleMapper;
import com.energy.enterprise.mapper.DomainTypeCatalogMapper;
import com.energy.site.entity.Site;
import com.energy.site.mapper.SiteMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 企业能源领域模型服务。
 *
 * <p>统一承载九类领域缺口的对象/关系/规则/事件：租户上下文强制隔离，
 * 站点可见性显式校验，类型必须在 V96 字典登记，JSON 属性只做数据序列化
 * 不执行脚本，事件按幂等键去重，重复写入返回 409。</p>
 */
@Service
@RequiredArgsConstructor
public class DomainModelService {

    private static final Pattern CODE_PATTERN = Pattern.compile("[A-Za-z0-9_.\\-:/]{1,128}");
    private static final Set<String> DOMAINS = Set.of(
            "asset", "market", "finance", "control", "ota", "data_quality", "energy", "ai", "integration");
    private static final Set<String> KINDS = Set.of("object", "relation", "rule", "event");

    private final DomainObjectMapper objectMapper;
    private final DomainRelationMapper relationMapper;
    private final DomainRuleMapper ruleMapper;
    private final DomainEventMapper eventMapper;
    private final DomainTypeCatalogMapper typeCatalogMapper;
    private final SiteMapper siteMapper;
    private final ObjectMapper objectMapperJson;

    /** 创建领域对象。 */
    public DomainObject createObject(DomainObjectRequest req) {
        validateObjectRequest(req);
        requireType(req.getDomain(), "object", req.getObjectType());
        DomainObject entity = new DomainObject();
        entity.setTenantId(tenantOfSite(req.getSiteId()));
        entity.setSiteId(req.getSiteId());
        entity.setDomain(req.getDomain());
        entity.setObjectType(req.getObjectType());
        entity.setCode(req.getCode());
        validateAndApplyAttributes(entity, req);
        entity.setStatus(req.getStatus() == null ? "active" : req.getStatus());
        entity.setVersion(1);
        entity.setEffectiveFrom(req.getEffectiveFrom());
        entity.setEffectiveTo(req.getEffectiveTo());
        entity.setCreatedBy(TenantContext.getUserId());
        entity.setCreateTime(LocalDateTime.now());
        try {
            objectMapper.insert(entity);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "领域对象编码已存在: " + req.getDomain() + "/"
                    + req.getObjectType() + "/" + req.getCode());
        }
        return entity;
    }

    /** 分页查询领域对象（站点维度可见性）。 */
    public Page<DomainObject> pageObjects(String domain, String objectType, Long siteId, long page, long size) {
        requireSiteOwnedVisible(siteId);
        LambdaQueryWrapper<DomainObject> query = new LambdaQueryWrapper<>();
        if (domain != null && !domain.isBlank()) {
            query.eq(DomainObject::getDomain, domain);
        }
        if (objectType != null && !objectType.isBlank()) {
            query.eq(DomainObject::getObjectType, objectType);
        }
        query.eq(DomainObject::getSiteId, siteId);
        query.orderByDesc(DomainObject::getId);
        return objectMapper.selectPage(new Page<>(page, size), query);
    }

    /** 更新领域对象（版本号乐观并发）。 */
    public DomainObject updateObject(Long id, DomainObjectRequest req, Integer expectedVersion) {
        validateObjectRequest(req);
        requireType(req.getDomain(), "object", req.getObjectType());
        DomainObject entity = requireObject(id);
        requireSiteOwnedVisible(entity.getSiteId());
        if (expectedVersion != null && !Objects.equals(expectedVersion, entity.getVersion())) {
            throw new BusinessException(409, "领域对象版本冲突");
        }
        int expected = expectedVersion == null ? entity.getVersion() : expectedVersion;
        entity.setDomain(req.getDomain());
        entity.setObjectType(req.getObjectType());
        entity.setCode(req.getCode());
        validateAndApplyAttributes(entity, req);
        entity.setStatus(req.getStatus() == null ? "active" : req.getStatus());
        entity.setEffectiveFrom(req.getEffectiveFrom());
        entity.setEffectiveTo(req.getEffectiveTo());
        entity.setUpdateTime(LocalDateTime.now());
        try {
            int updated = objectMapper.updateWithVersion(entity, entity.getTenantId(), expected);
            if (updated == 0) {
                throw new BusinessException(409, "领域对象版本冲突");
            }
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "领域对象编码已存在");
        }
        entity.setVersion(expected + 1);
        return entity;
    }

    /** 创建领域关系（两端对象必须存在且同租户同站点可见）。 */
    public DomainRelation createRelation(DomainRelationRequest req) {
        if (req == null || req.getDomain() == null || req.getRelationType() == null
                || req.getFromObjectId() == null || req.getToObjectId() == null) {
            throw new BusinessException("domain/relationType/fromObjectId/toObjectId 不能为空");
        }
        requireType(req.getDomain(), "relation", req.getRelationType());
        if (Objects.equals(req.getFromObjectId(), req.getToObjectId())) {
            throw new BusinessException("关系两端不能相同");
        }
        DomainObject from = requireObject(req.getFromObjectId());
        DomainObject to = requireObject(req.getToObjectId());
        if (!Objects.equals(from.getTenantId(), to.getTenantId())
                || !Objects.equals(from.getSiteId(), to.getSiteId())
                || !Objects.equals(from.getDomain(), req.getDomain())
                || !Objects.equals(to.getDomain(), req.getDomain())) {
            throw new BusinessException(400, "关系两端对象不属于同一租户/站点/领域");
        }
        requireSiteOwnedVisible(from.getSiteId());
        DomainRelation relation = new DomainRelation();
        relation.setTenantId(tenantOfSite(from.getSiteId()));
        relation.setSiteId(from.getSiteId());
        relation.setDomain(req.getDomain());
        relation.setRelationType(req.getRelationType());
        relation.setFromObjectId(req.getFromObjectId());
        relation.setToObjectId(req.getToObjectId());
        DomainSchemaValidator.validateRelation(req.getDomain(), req.getRelationType(), req.getAttributes());
        relation.setAttributes(req.getAttributes());
        relation.setStatus("active");
        relation.setValidFrom(req.getValidFrom());
        relation.setValidTo(req.getValidTo());
        relation.setCreateTime(LocalDateTime.now());
        try {
            relationMapper.insert(relation);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "领域关系已存在");
        }
        return relation;
    }

    /** 查询某领域对象的出边/入边，支持拓扑、分录、编排和平衡图遍历。 */
    public List<DomainRelation> relations(String domain, Long objectId, boolean inbound) {
        if (domain == null || domain.isBlank() || objectId == null) {
            throw new BusinessException("domain/objectId 不能为空");
        }
        DomainObject object = requireObject(objectId);
        requireSiteOwnedVisible(object.getSiteId());
        LambdaQueryWrapper<DomainRelation> query = new LambdaQueryWrapper<DomainRelation>()
                .eq(DomainRelation::getTenantId, object.getTenantId())
                .eq(DomainRelation::getDomain, domain)
                .eq(inbound ? DomainRelation::getToObjectId : DomainRelation::getFromObjectId, objectId)
                .eq(DomainRelation::getStatus, "active")
                .and(wrapper -> wrapper.isNull(DomainRelation::getValidFrom)
                        .or().le(DomainRelation::getValidFrom, LocalDate.now()))
                .and(wrapper -> wrapper.isNull(DomainRelation::getValidTo)
                        .or().ge(DomainRelation::getValidTo, LocalDate.now()))
                .orderByDesc(DomainRelation::getId);
        return relationMapper.selectList(query);
    }

    /** 更新关系状态、属性和有效期。 */
    public DomainRelation updateRelation(Long id, DomainRelationUpdateRequest req) {
        if (req == null) {
            throw new BusinessException("请求不能为空");
        }
        DomainRelation relation = requireRelation(id);
        requireSiteOwnedVisible(relation.getSiteId());
        if (req.getValidFrom() != null && req.getValidTo() != null
                && req.getValidFrom().isAfter(req.getValidTo())) {
            throw new BusinessException("validFrom 不能晚于 validTo");
        }
        DomainSchemaValidator.validateRelation(relation.getDomain(), relation.getRelationType(), req.getAttributes());
        if (req.getAttributes() != null) {
            relation.setAttributes(req.getAttributes());
        }
        if (req.getStatus() != null) {
            relation.setStatus(req.getStatus());
        }
        relation.setValidFrom(req.getValidFrom());
        relation.setValidTo(req.getValidTo());
        relationMapper.updateById(relation);
        return relation;
    }

    /** 创建声明式规则。 */
    public DomainRule createRule(DomainRuleRequest req) {
        if (req == null || req.getDomain() == null || req.getRuleType() == null || req.getCode() == null) {
            throw new BusinessException("domain/ruleType/code 不能为空");
        }
        requireType(req.getDomain(), "rule", req.getRuleType());
        requireSiteOwnedVisible(req.getSiteId());
        DomainRule rule = new DomainRule();
        rule.setTenantId(tenantOfSite(req.getSiteId()));
        rule.setSiteId(req.getSiteId());
        rule.setDomain(req.getDomain());
        rule.setRuleType(req.getRuleType());
        rule.setCode(req.getCode());
        rule.setName(req.getName() == null ? req.getCode() : req.getName());
        validateExpression(req.getExpression());
        rule.setExpression(req.getExpression());
        rule.setSeverity(req.getSeverity() == null ? "info" : req.getSeverity());
        rule.setEnabled(req.getEnabled() == null || req.getEnabled());
        rule.setVersion(1);
        rule.setCreateTime(LocalDateTime.now());
        try {
            ruleMapper.insert(rule);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "领域规则已存在");
        }
        return rule;
    }

    /** 按规则类型评估对象属性；只支持声明式条件，不执行脚本。 */
    public List<Map<String, Object>> evaluate(String domain, String ruleType, Long objectId) {
        DomainObject object = requireObject(objectId);
        requireSiteOwnedVisible(object.getSiteId());
        if (!Objects.equals(object.getDomain(), domain)) {
            throw new BusinessException(400, "对象不属于领域 " + domain);
        }
        List<DomainRule> rules = ruleMapper.selectList(new LambdaQueryWrapper<DomainRule>()
                .eq(DomainRule::getTenantId, object.getTenantId())
                .eq(DomainRule::getDomain, domain)
                .eq(DomainRule::getRuleType, ruleType)
                .and(wrapper -> wrapper.isNull(DomainRule::getSiteId)
                        .or().eq(DomainRule::getSiteId, object.getSiteId()))
                .eq(DomainRule::getEnabled, true)
                .orderByAsc(DomainRule::getId));
        Map<String, Object> attributes = object.getAttributes();
        return rules.stream().map(rule -> {
            Map<String, Object> expression = rule.getExpression();
            RuleExpressionEvaluator.RuleEvaluation evaluation =
                    RuleExpressionEvaluator.evaluate(expression, attributes);
            Map<String, Object> result = new java.util.LinkedHashMap<>();
            result.put("ruleId", rule.getId());
            result.put("code", rule.getCode());
            result.put("name", rule.getName());
            result.put("severity", rule.getSeverity());
            result.put("matched", evaluation.matched());
            result.put("reason", evaluation.reason());
            return result;
        }).toList();
    }

    /** 更新规则定义或启用状态。 */
    public DomainRule updateRule(Long id, DomainRuleUpdateRequest req) {
        if (req == null) {
            throw new BusinessException("请求不能为空");
        }
        DomainRule rule = requireRule(id);
        requireSiteOwnedVisible(rule.getSiteId());
        if (req.getName() != null) {
            rule.setName(req.getName());
        }
        if (req.getExpression() != null) {
            validateExpression(req.getExpression());
            rule.setExpression(req.getExpression());
        }
        if (req.getSeverity() != null) {
            rule.setSeverity(req.getSeverity());
        }
        if (req.getEnabled() != null) {
            rule.setEnabled(req.getEnabled());
        }
        int expected = rule.getVersion() == null ? 1 : rule.getVersion();
        rule.setUpdateTime(LocalDateTime.now());
        int updated = ruleMapper.updateWithVersion(rule, rule.getTenantId(), expected);
        if (updated == 0) {
            throw new BusinessException(409, "领域规则版本冲突");
        }
        rule.setVersion(expected + 1);
        return rule;
    }

    /** 登记领域事件；eventKey 重复返回原事件（幂等 200，不重复审计）。 */
    public DomainEvent recordEvent(DomainEventRequest req) {
        if (req == null || req.getDomain() == null || req.getEventType() == null || req.getEventKey() == null) {
            throw new BusinessException("domain/eventType/eventKey 不能为空");
        }
        requireType(req.getDomain(), "event", req.getEventType());
        requireSiteOwnedVisible(req.getSiteId());
        if (req.getObjectId() != null) {
            Long objectSite = objectSite(req.getObjectId());
            if (!Objects.equals(objectSite, req.getSiteId())) {
                throw new BusinessException(400, "事件对象不归属事件站点");
            }
        }
        Long targetTenantId = tenantOfSite(req.getSiteId());
        DomainEvent existing = eventMapper.selectOne(new LambdaQueryWrapper<DomainEvent>()
                .eq(DomainEvent::getTenantId, targetTenantId)
                .eq(DomainEvent::getEventType, req.getEventType())
                .eq(DomainEvent::getEventKey, req.getEventKey()));
        if (existing != null) {
            return existing;
        }
        DomainEvent event = new DomainEvent();
        event.setTenantId(targetTenantId);
        event.setSiteId(req.getSiteId());
        event.setDomain(req.getDomain());
        event.setEventType(req.getEventType());
        event.setObjectId(req.getObjectId());
        event.setEventKey(req.getEventKey());
        event.setPayload(toJson(req.getPayload()));
        event.setOutcome("recorded");
        event.setCreateTime(LocalDateTime.now());
        try {
            eventMapper.insert(event);
        } catch (DuplicateKeyException e) {
            DomainEvent concurrent = eventMapper.selectOne(new LambdaQueryWrapper<DomainEvent>()
                    .eq(DomainEvent::getTenantId, targetTenantId)
                    .eq(DomainEvent::getEventType, req.getEventType())
                    .eq(DomainEvent::getEventKey, req.getEventKey()));
            if (concurrent != null) {
                return concurrent;
            }
            throw new BusinessException(409, "领域事件写入冲突");
        }
        return event;
    }

    /** 领域类型字典：暴露模型覆盖清单。 */
    public List<DomainTypeCatalog> catalog(String domain, String kind) {
        LambdaQueryWrapper<DomainTypeCatalog> query = new LambdaQueryWrapper<>();
        if (domain != null && !domain.isBlank()) {
            query.eq(DomainTypeCatalog::getDomain, domain);
        }
        if (kind != null && !kind.isBlank()) {
            query.eq(DomainTypeCatalog::getKind, kind);
        }
        query.orderByAsc(DomainTypeCatalog::getDomain, DomainTypeCatalog::getKind, DomainTypeCatalog::getTypeCode);
        return typeCatalogMapper.selectList(query);
    }

    private void validateObjectRequest(DomainObjectRequest req) {
        if (req == null || req.getDomain() == null || req.getObjectType() == null || req.getCode() == null) {
            throw new BusinessException("domain/objectType/code 不能为空");
        }
        if (!DOMAINS.contains(req.getDomain())) {
            throw new BusinessException("domain 必须是 " + DOMAINS);
        }
        if (!CODE_PATTERN.matcher(req.getCode()).matches()) {
            throw new BusinessException("code 非法（1-128 位字母数字与 .-_:/）");
        }
        requireSiteOwnedVisible(req.getSiteId());
        if (req.getEffectiveFrom() != null && req.getEffectiveTo() != null
                && req.getEffectiveFrom().isAfter(req.getEffectiveTo())) {
            throw new BusinessException("effectiveFrom 不能晚于 effectiveTo");
        }
    }

    private void requireType(String domain, String kind, String typeCode) {
        if (!DOMAINS.contains(domain) || !KINDS.contains(kind) || typeCode == null || typeCode.isBlank()) {
            throw new BusinessException("领域类型参数非法");
        }
        Long count = typeCatalogMapper.selectCount(new LambdaQueryWrapper<DomainTypeCatalog>()
                .eq(DomainTypeCatalog::getDomain, domain)
                .eq(DomainTypeCatalog::getKind, kind)
                .eq(DomainTypeCatalog::getTypeCode, typeCode));
        if (count == null || count == 0) {
            throw new BusinessException(400, "未登记的领域类型: " + domain + "/" + kind + "/" + typeCode);
        }
    }

    private DomainObject requireObject(Long id) {
        DomainObject object = objectMapper.selectById(id);
        if (object == null) {
            throw new BusinessException(404, "领域对象不存在");
        }
        if (!TenantContext.isCrossTenant() && !Objects.equals(object.getTenantId(), currentTenantId())) {
            throw new BusinessException(404, "领域对象不存在");
        }
        return object;
    }

    private DomainRelation requireRelation(Long id) {
        DomainRelation relation = relationMapper.selectById(id);
        if (relation == null
                || (!TenantContext.isCrossTenant()
                    && !Objects.equals(relation.getTenantId(), currentTenantId()))) {
            throw new BusinessException(404, "领域关系不存在");
        }
        return relation;
    }

    private DomainRule requireRule(Long id) {
        DomainRule rule = ruleMapper.selectById(id);
        if (rule == null
                || (!TenantContext.isCrossTenant()
                    && !Objects.equals(rule.getTenantId(), currentTenantId()))) {
            throw new BusinessException(404, "领域规则不存在");
        }
        return rule;
    }

    private Long objectSite(Long objectId) {
        if (objectId == null) {
            throw new BusinessException("objectId 不能为空");
        }
        return requireObject(objectId).getSiteId();
    }

    private String toJson(Map<String, Object> value) {
        if (value == null) {
            return "{}";
        }
        try {
            return objectMapperJson.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new BusinessException(500, "属性序列化失败");
        }
    }

    private static Long currentTenantId() {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new BusinessException(403, "缺少租户上下文");
        }
        return tenantId;
    }

    private static void requireSiteVisible(Long siteId) {
        try {
            TenantContext.requireSiteVisible(siteId);
        } catch (SecurityException e) {
            throw new BusinessException(403, e.getMessage());
        }
    }

    private void requireSiteOwnedVisible(Long siteId) {
        requireSiteVisible(siteId);
        Site site = siteMapper.selectById(siteId);
        boolean crossTenant = TenantContext.isCrossTenant();
        if (site == null || (!crossTenant && !Objects.equals(site.getTenantId(), currentTenantId()))) {
            throw new BusinessException(403, "无权访问站点: " + siteId);
        }
    }

    /** 站点所属租户；平台超管跨租户时归属站点租户，而非操作者租户。 */
    private Long tenantOfSite(Long siteId) {
        Site site = siteMapper.selectById(siteId);
        if (site == null) {
            throw new BusinessException(403, "无权访问站点: " + siteId);
        }
        if (!TenantContext.isCrossTenant() && !Objects.equals(site.getTenantId(), currentTenantId())) {
            throw new BusinessException(403, "无权访问站点: " + siteId);
        }
        return TenantContext.isCrossTenant() ? site.getTenantId() : currentTenantId();
    }

    private void validateAndApplyAttributes(DomainObject entity, DomainObjectRequest req) {
        DomainSchemaValidator.validateObject(req.getDomain(), req.getObjectType(), req.getAttributes());
        entity.setName(req.getName());
        entity.setAttributes(req.getAttributes());
    }

    private void validateExpression(Map<String, Object> expression) {
        if (expression == null || expression.isEmpty()) {
            throw new BusinessException("规则表达式不能为空");
        }
        RuleExpressionEvaluator.validate(expression);
    }
}
