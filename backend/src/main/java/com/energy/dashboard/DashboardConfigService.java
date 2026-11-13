package com.energy.dashboard;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.dashboard.mapper.DashboardConfigMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 可配置看板服务：草稿/发布两态（吸收云捷预览-发布设计）。
 *
 * <p>布局 JSON 结构：{@code {cards:[{id,type,title,x,y,w,h,opts}]}}，画布 1920×1080 像素坐标。
 * 卡片 type 白名单：power-curve / composition / ranking / soc / load / alerts / cptrend
 * （cptrend 为虚拟点位曲线，opts.code 指定点位编码）。</p>
 *
 * <p>发布即把 draft_json 复制到 published_json；未发布时前端回退内置布局。布局 JSON
 * 在保存时做结构与数值校验（越界坐标/未知类型拒绝），存储的内容必然可安全渲染。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DashboardConfigService {

    /** 允许的卡片类型（前端渲染器逐类型实现） */
    private static final Set<String> CARD_TYPES = Set.of(
            "power-curve", "composition", "ranking", "soc", "load", "kpi", "alerts", "cptrend");
    /** 每种内置卡片最多一张（渲染器按类型挂既有图表实例） */
    private static final Set<String> SINGLETON_TYPES = Set.of(
            "power-curve", "composition", "ranking", "soc", "load", "kpi", "alerts");
    /** 画布尺寸（与 BigScreen 的 1920×1080 等比缩放一致） */
    public static final int CANVAS_W = 1920;
    public static final int CANVAS_H = 1080;

    private final DashboardConfigMapper mapper;
    private final ObjectMapper objectMapper;

    public List<DashboardConfig> list() {
        return mapper.selectList(new LambdaQueryWrapper<DashboardConfig>()
                .eq(DashboardConfig::getTenantId, currentTenantId())
                .orderByAsc(DashboardConfig::getId));
    }

    public DashboardConfig mustGetOwned(Long id) {
        DashboardConfig config = mapper.selectById(id);
        if (config == null || !Objects.equals(config.getTenantId(), currentTenantId())) {
            throw new BusinessException(404, "看板不存在");
        }
        return config;
    }

    /** 默认看板（id 最小的一条；无则 null，前端回退内置布局）。 */
    public DashboardConfig defaultBoard() {
        List<DashboardConfig> all = list();
        return all.isEmpty() ? null : all.get(0);
    }

    /** 删除看板（R138 走查补：残留看板会永久占据 defaultBoard 首位，须有清理路径）。 */
    @Transactional
    public void delete(Long id) {
        mustGetOwned(id);
        mapper.deleteById(id);
    }

    @Transactional
    public DashboardConfig create(String name, String draftJson) {
        if (name == null || name.isBlank() || name.length() > 128) {
            throw new BusinessException("看板名须为 1-128 字");
        }
        validateLayout(draftJson);
        DashboardConfig config = new DashboardConfig();
        config.setTenantId(currentTenantId());
        config.setName(name);
        config.setDraftJson(draftJson);
        try {
            mapper.insert(config);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "同名看板已存在: " + name);
        }
        return config;
    }

    /** 保存草稿（结构校验 + 全量替换）。 */
    @Transactional
    public DashboardConfig saveDraft(Long id, String draftJson) {
        DashboardConfig config = mustGetOwned(id);
        validateLayout(draftJson);
        config.setDraftJson(draftJson);
        config.setUpdateTime(LocalDateTime.now());
        mapper.updateById(config);
        return config;
    }

    /** 发布：draft → published（原子复制）。 */
    @Transactional
    public DashboardConfig publish(Long id) {
        DashboardConfig config = mustGetOwned(id);
        validateLayout(config.getDraftJson());
        config.setPublishedJson(config.getDraftJson());
        config.setPublishTime(LocalDateTime.now());
        config.setUpdateTime(LocalDateTime.now());
        mapper.updateById(config);
        log.info("看板发布: id={}, name={}", config.getId(), config.getName());
        return config;
    }

    /** 结构与坐标校验：类型白名单、内置类型去重、坐标在画布内、cptrend 须带 opts.code。 */
    private void validateLayout(String draftJson) {
        JsonNode root;
        try {
            root = objectMapper.readTree(draftJson == null ? "null" : draftJson);
        } catch (Exception e) {
            throw new BusinessException(400, "布局 JSON 非法: " + e.getMessage());
        }
        JsonNode cards = root.get("cards");
        if (root.get("cards") == null || !cards.isArray()) {
            throw new BusinessException(400, "布局须含 cards 数组");
        }
        Set<String> seenTypes = new java.util.HashSet<>();
        Set<String> seenIds = new java.util.HashSet<>();
        for (JsonNode card : cards) {
            String id = card.path("id").asText("");
            if (id.isBlank() || id.length() > 64 || !seenIds.add(id)) {
                throw new BusinessException(400, "卡片 id 非法或重复: " + id);
            }
            if (card.path("title").asText("").length() > 64) {
                throw new BusinessException(400, "卡片标题过长（>64 字）: " + id);
            }
            String type = card.path("type").asText("");
            if (!CARD_TYPES.contains(type)) {
                throw new BusinessException(400, "未知卡片类型: " + type);
            }
            if (SINGLETON_TYPES.contains(type) && !seenTypes.add(type)) {
                throw new BusinessException(400, "内置卡片类型重复: " + type);
            }
            int x = card.path("x").asInt(-1);
            int y = card.path("y").asInt(-1);
            int w = card.path("w").asInt(0);
            int h = card.path("h").asInt(0);
            // long 运算防 int 溢出旁路（复审 P2-1：x+w 溢出为负可绕过越界校验）
            long x2 = (long) x + w;
            long y2 = (long) y + h;
            if (x < 0 || y < 0 || w < 160 || h < 120 || x2 > CANVAS_W || y2 > CANVAS_H) {
                throw new BusinessException(400, "卡片 " + type + " 坐标/尺寸越界（画布 " + CANVAS_W + "×" + CANVAS_H + "）");
            }
            if ("cptrend".equals(type) && card.path("opts").path("code").asText("").isBlank()) {
                throw new BusinessException(400, "虚拟点位卡片须指定 opts.code");
            }
        }
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
