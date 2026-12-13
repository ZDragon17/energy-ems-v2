package com.energy.oneline;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.oneline.mapper.OneLineDiagramMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 一次图服务：站点电气主接线的 CRUD + 发布（草稿/发布两态）。
 *
 * <p>svg_json 结构（保存时校验，存储内容必然可安全渲染）：</p>
 * <pre>{ "nodes": [ { "id":"n1", "type":"busbar|breaker|disconnector|transformer|
 *   load|pv|storage|meter", "x":0..4000, "y":0..2400, "label":"…",
 *   "bindings": [ { "metric":"activePower", "role":"value|status" } ] } ],
 *   "links": [ { "from":"n1", "to":"n2" } ] }</pre>
 *
 * <p>遥测值/遥信状态的实时数据由前端经 /api/realtime/stream 与 devices 状态接口取，
 * 后端只存拓扑与绑定关系——不复制实时数据到图 JSON（复审期 1 同款原则：发布的是结构不是快照）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OneLineDiagramService {

    /** 图元类型白名单 */
    private static final Set<String> NODE_TYPES = Set.of(
            "busbar", "breaker", "disconnector", "transformer", "load", "pv", "storage", "meter");
    /** 绑定角色：value=遥测数值显示，status=遥信状态（开关分合） */
    private static final Set<String> BINDING_ROLES = Set.of("value", "status");
    /** 画布尺寸（设计器与运行态一致） */
    public static final int CANVAS_W = 4000;
    public static final int CANVAS_H = 2400;

    private final OneLineDiagramMapper mapper;
    private final com.energy.site.mapper.SiteMapper siteMapper;
    private final ObjectMapper objectMapper;

    /** 站点一次图列表（运行态选择器 + 管理共用）。 */
    public List<OneLineDiagram> listBySite(Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        return mapper.selectList(new LambdaQueryWrapper<OneLineDiagram>()
                .eq(OneLineDiagram::getSiteId, siteId)
                .eq(OneLineDiagram::getTenantId, currentTenantId())
                .orderByAsc(OneLineDiagram::getName));
    }

    public OneLineDiagram mustGetOwned(Long id) {
        OneLineDiagram d = mapper.selectById(id);
        if (d == null || !Objects.equals(d.getTenantId(), currentTenantId())) {
            throw new BusinessException(404, "一次图不存在");
        }
        TenantContext.assertSiteVisible(d.getSiteId());
        return d;
    }

    @Transactional
    public OneLineDiagram create(Long siteId, String name, String svgJson) {
        validateName(name);
        // 站点不存在时写入会产生孤儿行（图挂不到任何站点，永不可达却占唯一索引）：
        // 与 EvcsPricingService 同口径（超管可见域全放行，assertSiteVisible 挡不住不存在站点）
        if (siteMapper.selectById(siteId) == null) {
            throw new BusinessException(404, "站点不存在");
        }
        TenantContext.assertSiteVisible(siteId);
        validateSvg(svgJson);
        OneLineDiagram d = new OneLineDiagram();
        d.setTenantId(currentTenantId());
        d.setSiteId(siteId);
        d.setName(name);
        d.setSvgJson(svgJson);
        d.setEnabled(1);
        try {
            mapper.insert(d);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "同站点下图名已存在: " + name);
        }
        return d;
    }

    /** 保存草稿（结构校验 + 全量替换）。 */
    @Transactional
    public OneLineDiagram saveSvg(Long id, String svgJson) {
        OneLineDiagram d = mustGetOwned(id);
        validateSvg(svgJson);
        d.setSvgJson(svgJson);
        d.setUpdateTime(LocalDateTime.now());
        mapper.updateById(d);
        return d;
    }

    /** 发布：svg → published（原子复制）。 */
    @Transactional
    public OneLineDiagram publish(Long id) {
        OneLineDiagram d = mustGetOwned(id);
        validateSvg(d.getSvgJson());
        d.setPublishedJson(d.getSvgJson());
        d.setPublishTime(LocalDateTime.now());
        d.setUpdateTime(LocalDateTime.now());
        mapper.updateById(d);
        log.info("一次图发布: id={}, siteId={}, name={}", d.getId(), d.getSiteId(), d.getName());
        return d;
    }

    /** 草稿重置为已发布版本（误编辑回退）。 */
    @Transactional
    public OneLineDiagram resetToPublished(Long id) {
        OneLineDiagram d = mustGetOwned(id);
        if (d.getPublishedJson() == null) {
            throw new BusinessException(409, "该图从未发布，无可回退版本");
        }
        d.setSvgJson(d.getPublishedJson());
        d.setUpdateTime(LocalDateTime.now());
        mapper.updateById(d);
        return d;
    }

    @Transactional
    public void delete(Long id) {
        mustGetOwned(id);
        // 全局 logic-delete（yml logic-delete-field: deleted）：deleteById 自动转 UPDATE SET deleted=1；
        // 手写 setDeleted(1)+updateById 会被框架从 SET 子句排除，删除静默失效（运行时实证）
        mapper.deleteById(id);
    }

    private void validateName(String name) {
        if (name == null || name.isBlank() || name.length() > 128) {
            throw new BusinessException("图名须为 1-128 字");
        }
    }

    /**
     * svg_json 结构校验：类型白名单、id 唯一、连线端点存在、坐标在画布内、绑定角色合法。
     */
    private void validateSvg(String svgJson) {
        JsonNode root;
        try {
            root = objectMapper.readTree(svgJson == null ? "null" : svgJson);
        } catch (Exception e) {
            throw new BusinessException(400, "一次图 JSON 非法: " + e.getMessage());
        }
        JsonNode nodes = root.get("nodes");
        JsonNode links = root.get("links");
        if (nodes == null || !nodes.isArray() || links == null || !links.isArray()) {
            throw new BusinessException(400, "一次图须含 nodes 与 links 数组");
        }
        Set<String> ids = new HashSet<>();
        // 数量上限（异构复审 P2-2：超大数组拖死前端渲染）
        if (nodes.size() > 200) {
            throw new BusinessException(400, "图元数量最多 200");
        }
        if (links.size() > 400) {
            throw new BusinessException(400, "连线数量最多 400");
        }
        for (JsonNode node : nodes) {
            String id = node.path("id").asText("");
            String type = node.path("type").asText("");
            if (id.isBlank() || id.length() > 64) {
                throw new BusinessException(400, "图元 id 非法: " + id);
            }
            if (!ids.add(id)) {
                throw new BusinessException(400, "图元 id 重复: " + id);
            }
            if (!NODE_TYPES.contains(type)) {
                throw new BusinessException(400, "未知图元类型: " + type);
            }
            // label 无长度上限会撑爆 svg_json（200 图元 × 任意长文本，仅受 HTTP body 限制）
            if (node.path("label").asText("").length() > 128) {
                throw new BusinessException(400, "图元 " + id + " label 过长（≤128 字符）");
            }
            int x = node.path("x").asInt(-1);
            int y = node.path("y").asInt(-1);
            if (x < 0 || y < 0 || x > CANVAS_W || y > CANVAS_H) {
                throw new BusinessException(400, "图元 " + id + " 坐标越界（画布 " + CANVAS_W + "×" + CANVAS_H + "）");
            }
            JsonNode bindings = node.path("bindings");
            // bindings 缺失视为空数组；存在但非数组直接拒绝（复审 P2-2：{}会被当对象迭代或前端崩溃）
            if (!bindings.isMissingNode() && !bindings.isArray()) {
                throw new BusinessException(400, "图元 " + id + " bindings 须为数组");
            }
            if (bindings.isArray() && bindings.size() > 10) {
                throw new BusinessException(400, "图元 " + id + " 绑定数量最多 10");
            }
            for (JsonNode b : bindings) {
                String metric = b.path("metric").asText("");
                if (metric.isBlank() || metric.length() > 64
                        || !metric.matches("[a-zA-Z0-9_.]+")) {
                    throw new BusinessException(400, "图元 " + id + " 绑定指标名非法: " + metric);
                }
                if (!BINDING_ROLES.contains(b.path("role").asText(""))) {
                    throw new BusinessException(400, "图元 " + id + " 绑定角色非法（value/status）");
                }
            }
        }
        for (JsonNode link : links) {
            String from = link.path("from").asText("");
            String to = link.path("to").asText("");
            if (!ids.contains(from) || !ids.contains(to)) {
                throw new BusinessException(400, "连线端点不存在: " + from + " → " + to);
            }
            if (from.equals(to)) {
                throw new BusinessException(400, "连线不可自环: " + from);
            }
        }
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
