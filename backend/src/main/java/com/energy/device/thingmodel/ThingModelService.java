package com.energy.device.thingmodel;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.common.support.ClusterSignals;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.device.thingmodel.mapper.ThingModelVersionMapper;
import com.energy.device.thingmodel.mapper.ThingRegisterMapMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 物模型注册与版本化（M2.2）。
 *
 * <p>结构校验（properties/functions/events 最小契约）→ 兼容性检查
 * （删除既有属性视为不兼容，需显式 force + 说明）→ 发布即快照：
 * 设备侧历史口径由版本快照锁定，物模型改动不追溯影响已发布设备。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ThingModelService {

    /** 物模型 JSON 上限：512KB（正常模型远小于此，防超大 payload 打爆 DB 行与解析器） */
    private static final int MAX_MODEL_JSON_BYTES = 512 * 1024;
    /** 寄存器映射条数上限：一张表 200 条寄存器已覆盖绝大多数网关 */
    private static final int MAX_REGISTER_MAP_SIZE = 200;
    /** Modbus 寄存器地址 16 位上限 */
    private static final int MAX_REGISTER_ADDR = 65535;
    /** 缩放系数上限（10 的幂次）：0~6 位小数已覆盖电量/电流类精度需求 */
    private static final int MAX_SCALE = 6;

    private final ThingModelVersionMapper versionMapper;
    private final ThingRegisterMapMapper registerMapMapper;
    private final SunSpecPointMapService sunSpecPointMapService;
    private final ThingPointMapFacade thingPointMapFacade;
    private final ProductTemplateMapper productTemplateMapper;
    private final ObjectMapper objectMapper;
    private final ClusterSignals clusterSignals;

    /**
     * 结构校验：至少一个区块；property 必带 metric/name/dataType；
     * function 必带 code/name；event 必带 type/name。校验失败列全所有问题。
     *
     * @param modelJson 物模型 JSON
     * @return 解析后的根节点
     */
    public JsonNode validate(String modelJson) {
        // 按字节判限：String.length() 是 UTF-16 字符数，多字节字符下实际可入 ~1.5MB
        if (modelJson != null && modelJson.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_MODEL_JSON_BYTES) {
            throw new BusinessException("物模型 JSON 超过 " + MAX_MODEL_JSON_BYTES / 1024 + "KB 上限");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(modelJson == null || modelJson.isBlank() ? "{}" : modelJson);
        } catch (Exception e) {
            // 不回透 parser 原始 message（可能含内部路径），仅提示修正 JSON
            throw new BusinessException("物模型不是合法 JSON，请检查语法后重试");
        }
        // 校验按 "{}" 放行，落库也必须规范化：model_json 列 NOT NULL，原样存 null 会撞
        // NOT NULL 约束返回 500（V10 schema）
        if (modelJson == null || modelJson.isBlank()) {
            modelJson = "{}";
        }
        List<String> errors = new ArrayList<>();
        boolean anySection = false;
        JsonNode props = root.get("properties");
        if (props != null && props.isArray() && !props.isEmpty()) {
            anySection = true;
            props.forEach(p -> checkFields(p, List.of("metric", "name", "dataType"), errors));
        }
        JsonNode funcs = root.get("functions");
        if (funcs != null && funcs.isArray() && !funcs.isEmpty()) {
            anySection = true;
            funcs.forEach(f -> checkFields(f, List.of("code", "name"), errors));
        }
        JsonNode events = root.get("events");
        if (events != null && events.isArray() && !events.isEmpty()) {
            anySection = true;
            events.forEach(e -> checkFields(e, List.of("type", "name"), errors));
        }
        if (!anySection) {
            errors.add("至少需要 properties/functions/events 之一且为非空数组");
        }
        if (!errors.isEmpty()) {
            throw new BusinessException("物模型校验失败: " + String.join("; ", errors));
        }
        return root;
    }

    /**
     * 发布物模型（校验 + 兼容检查 + 版本快照）。
     *
     * @param productId 产品模板ID
     * @param modelJson 物模型 JSON
     * @param force     存在不兼容变更时是否强制发布
     * @return 新版本快照
     */
    @Transactional
    public ThingModelVersion publish(Long productId, String modelJson, boolean force) {
        JsonNode root = validate(modelJson);
        ThingModelVersion prev = latest(productId);

        List<String> removed = removedProperties(prev, root);
        String compatNote = null;
        if (!removed.isEmpty()) {
            if (!force) {
                throw new BusinessException("物模型删除既有属性属不兼容变更, 需 force+说明: " + removed);
            }
            compatNote = "不兼容发布, 删除属性: " + String.join(",", removed);
        }

        ThingModelVersion version = new ThingModelVersion();
        // 多租户收口：tenantId 从上下文取（原硬编码 1L 会把多租户物模型写进同一租户）
        version.setTenantId(currentTenantId());
        version.setProductId(productId);
        version.setVersionNo(prev == null ? 1 : prev.getVersionNo() + 1);
        version.setModelJson(modelJson);
        version.setCompatNote(compatNote);
        version.setCreateTime(LocalDateTime.now());
        try {
            versionMapper.insert(version);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 复审 CC-05②：并发发布撞 UNIQUE(product_id,version_no)（V10），败者 500→409 引导重试
            throw new BusinessException(409, "物模型并发发布冲突（version_no=" + version.getVersionNo()
                    + "），请重试");
        }
        // V90：模型版本与点位映射版本同口径——把当前生效映射复制为新版本快照，
        // 旧版本映射保持不动，历史帧可用 (productId, versionNo) 复现解码口径。
        snapshotRegisterMapToVersion(productId, version.getVersionNo());
        sunSpecPointMapService.snapshotToVersion(productId, version.getVersionNo());

        // 单一事实源收口：发布内容同步回写产品模板草稿（与版本快照同事务）。
        // 前端草稿读 product_template.thing_model_json，不回写会导致发布后草稿回退到旧模型。
        ProductTemplate product = productTemplateMapper.selectById(productId);
        if (product == null) {
            throw new BusinessException(404, "产品模板不存在: " + productId);
        }
        product.setThingModelJson(modelJson);
        product.setUpdateTime(LocalDateTime.now());
        productTemplateMapper.updateById(product);
        // 复审 3.3 / M-03：短码缓存改为提交后失效——事务内 evict 会让并发读在提交前
        // reload 到旧映射并缓存，最长 TTL(5min) 内新短码不生效。
        // 无同步上下文（非事务直调）时退化为立即失效，避免 registerSynchronization 抛异常。
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    thingPointMapFacade.evict(productId);
                }
            });
        } else {
            thingPointMapFacade.evict(productId);
        }
        log.info("thing model published: product={}, version={}, compat={}",
                productId, version.getVersionNo(), compatNote == null ? "兼容" : compatNote);
        return version;
    }

    /** 产品最新版本（未发布过返回 null） */
    public ThingModelVersion latest(Long productId) {
        return versionMapper.selectOne(new LambdaQueryWrapper<ThingModelVersion>()
                .eq(ThingModelVersion::getProductId, productId)
                .orderByDesc(ThingModelVersion::getVersionNo)
                .last("LIMIT 1"));
    }

    /** 产品全部历史版本（新→旧） */
    public List<ThingModelVersion> versions(Long productId) {
        return versionMapper.selectList(new LambdaQueryWrapper<ThingModelVersion>()
                .eq(ThingModelVersion::getProductId, productId)
                .orderByDesc(ThingModelVersion::getVersionNo));
    }

    /**
     * 保存产品寄存器映射（全量替换：先删后插，与指标集合保持一致）。
     *
     * @param productId 产品模板ID
     * @param mappings  映射列表
     */
    @Transactional
    public void saveRegisterMap(Long productId, List<ThingRegisterMap> mappings) {
        if (mappings.size() > MAX_REGISTER_MAP_SIZE) {
            throw new BusinessException("寄存器映射超过 " + MAX_REGISTER_MAP_SIZE + " 条上限");
        }
        for (ThingRegisterMap m : mappings) {
            if (m.getMetric() == null || m.getMetric().isBlank()) {
                throw new BusinessException("寄存器映射 metric 不能为空");
            }
            if (m.getRegisterAddr() == null || m.getRegisterAddr() <= 0
                    || m.getRegisterAddr() > MAX_REGISTER_ADDR) {
                throw new BusinessException("寄存器地址须为 1~65535 内的整数: " + m.getMetric());
            }
            if (m.getScale() == null || m.getScale() < 0 || m.getScale() > MAX_SCALE) {
                throw new BusinessException("缩放系数须为 0~" + MAX_SCALE + " 的整数: " + m.getMetric());
            }
            if (m.getRegisterType() == null || m.getRegisterType().isBlank()) {
                m.setRegisterType("holding");
            }
        }
        // 同一地址重复映射会让解码结果互相覆盖（后者静默胜出），入口直接拒绝
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (ThingRegisterMap m : mappings) {
            if (!seen.add(m.getRegisterAddr())) {
                throw new BusinessException("寄存器地址重复映射: " + m.getRegisterAddr() + " (" + m.getMetric() + ")");
            }
        }
        // V90：写入当前生效版本（存量为 1），历史版本映射不被覆盖。
        int version = registerMapMapper.currentVersion(productId);
        registerMapMapper.delete(new LambdaQueryWrapper<ThingRegisterMap>()
                .eq(ThingRegisterMap::getProductId, productId)
                .eq(ThingRegisterMap::getVersionNo, version));
        for (ThingRegisterMap m : mappings) {
            m.setId(null);
            m.setTenantId(currentTenantId());
            m.setProductId(productId);
            m.setVersionNo(version);
            m.setCreateTime(LocalDateTime.now());
            registerMapMapper.insert(m);
        }
        clusterSignals.evictAfterCommit(ClusterSignals.Cache.REGISTER_MAP, productId.toString());
    }

    /** 产品当前生效的寄存器映射（codec 经 RegisterMapCache 消费，管理端直查用） */
    public List<ThingRegisterMap> registerMapOf(Long productId) {
        return registerMapMapper.selectCurrent(productId);
    }

    /** 指定历史版本的寄存器映射（物模型版本回看） */
    public List<ThingRegisterMap> registerMapOf(Long productId, int versionNo) {
        return registerMapMapper.selectByVersion(productId, versionNo);
    }

    private void snapshotRegisterMapToVersion(Long productId, int newVersionNo) {
        for (ThingRegisterMap m : registerMapMapper.selectCurrent(productId)) {
            ThingRegisterMap copy = new ThingRegisterMap();
            copy.setTenantId(m.getTenantId());
            copy.setProductId(productId);
            copy.setVersionNo(newVersionNo);
            copy.setMetric(m.getMetric());
            copy.setRegisterAddr(m.getRegisterAddr());
            copy.setRegisterType(m.getRegisterType());
            copy.setScale(m.getScale());
            copy.setCreateTime(LocalDateTime.now());
            registerMapMapper.insert(copy);
        }
    }

    /** 上一版有而新模型没有的 property metric 列表（不兼容项） */
    private List<String> removedProperties(ThingModelVersion prev, JsonNode next) {
        if (prev == null) {
            return List.of();
        }
        try {
            JsonNode prevRoot = objectMapper.readTree(prev.getModelJson());
            Set<String> prevMetrics = metricsOf(prevRoot);
            Set<String> nextMetrics = metricsOf(next);
            Set<String> removed = new LinkedHashSet<>(prevMetrics);
            removed.removeAll(nextMetrics);
            return new ArrayList<>(removed);
        } catch (Exception e) {
            // 上一版快照损坏按无历史处理（不阻塞新发布），留日志供排查
            log.warn("prev thing model unparseable, skip compat check", e);
            return List.of();
        }
    }

    private Set<String> metricsOf(JsonNode root) {
        Set<String> out = new LinkedHashSet<>();
        JsonNode props = root.get("properties");
        if (props != null) {
            props.forEach(p -> {
                if (p.hasNonNull("metric")) {
                    out.add(p.get("metric").asText());
                }
            });
        }
        return out;
    }

    private void checkFields(JsonNode node, List<String> fields, List<String> errors) {
        for (String f : fields) {
            if (!node.hasNonNull(f)) {
                errors.add(f + " 缺失");
            }
        }
    }

    /**
     * 一致性校验：物模型 properties 的 metric 与两套点位映射的覆盖关系。
     *
     * <p>映射为空的产品（回落 codec 内置映射）不报缺失，避免老产品导入即被拦。
     * 同时校验 property.code 作为 MQTT 紧凑上报短码的唯一性。</p>
     */
    public List<String> consistencyIssues(Long productId, String modelJson) {
        JsonNode root = validate(modelJson);
        List<String> issues = new ArrayList<>();
        Set<String> declared = metricsOf(root);

        Set<String> mapped = new java.util.LinkedHashSet<>();
        for (ThingRegisterMap m : registerMapMapper.selectCurrent(productId)) {
            mapped.add(m.getMetric());
        }
        for (SunSpecPointMap m : sunSpecPointMapService.sunSpecMapOf(productId)) {
            mapped.add(m.getMetric());
        }

        if (!mapped.isEmpty()) {
            Set<String> missing = new LinkedHashSet<>(declared);
            missing.removeAll(mapped);
            if (!missing.isEmpty()) {
                issues.add("物模型属性未配置点位映射: " + String.join(",", missing));
            }
        }
        Set<String> unused = new LinkedHashSet<>(mapped);
        unused.removeAll(declared);
        if (!unused.isEmpty()) {
            issues.add("点位映射引用了未声明的物模型属性: " + String.join(",", unused));
        }

        // MQTT 紧凑上报的短码唯一性
        Set<String> shortCodes = new java.util.HashSet<>();
        JsonNode props = root.get("properties");
        if (props != null && props.isArray()) {
            for (JsonNode p : props) {
                String code = p.hasNonNull("code") ? p.get("code").asText() : null;
                String metric = p.hasNonNull("metric") ? p.get("metric").asText() : null;
                if (code != null && !shortCodes.add(code)) {
                    issues.add("物模型属性短码重复: " + code);
                }
                if (code == null && metric != null) {
                    issues.add("物模型属性未定义 code 短码（MQTT 紧凑上报需要）: " + metric);
                }
            }
        }
        return issues;
    }

    /**
     * 从同类产品派生新产品：复制指定版本的物模型快照 + 两套点位映射。
     * 派生是"一类设备后续接入"的入口——同类设备只改SN/站点，不再从零配映射。
     */
    @Transactional
    public ProductTemplate derive(Long parentId, int versionNo, String name,
                                  String manufacturer, String model) {
        ProductTemplate parent = productTemplateMapper.selectById(parentId);
        if (parent == null) {
            throw new BusinessException(404, "父产品模板不存在: " + parentId);
        }
        if (name == null || name.isBlank()) {
            throw new BusinessException("派生产品名称不能为空");
        }
        ThingModelVersion source = versionMapper.selectOne(new LambdaQueryWrapper<ThingModelVersion>()
                .eq(ThingModelVersion::getProductId, parentId)
                .eq(ThingModelVersion::getVersionNo, versionNo)
                .last("LIMIT 1"));
        if (source == null) {
            throw new BusinessException(404, "父产品物模型版本不存在: " + parentId + "/v" + versionNo);
        }

        ProductTemplate child = new ProductTemplate();
        child.setTenantId(currentTenantId());
        child.setParentId(parentId);
        child.setSourceVersionNo(versionNo);
        child.setTypeId(parent.getTypeId());
        child.setCategory(parent.getCategory());
        child.setName(name);
        child.setManufacturerId(parent.getManufacturerId());
        child.setManufacturer(manufacturer == null ? parent.getManufacturer() : manufacturer);
        child.setModel(model == null ? parent.getModel() : model);
        child.setThingModelJson(source.getModelJson());
        child.setStatus(1);
        child.setCreateTime(LocalDateTime.now());
        child.setUpdateTime(LocalDateTime.now());
        try {
            productTemplateMapper.insert(child);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "派生产品插入冲突，请重试");
        }

        // 映射复制为子产品 v1；子产品后续发布自己的 v2 时互不干扰。
        for (ThingRegisterMap m : registerMapMapper.selectByVersion(parentId, versionNo)) {
            ThingRegisterMap copy = new ThingRegisterMap();
            copy.setTenantId(currentTenantId());
            copy.setProductId(child.getId());
            copy.setVersionNo(1);
            copy.setMetric(m.getMetric());
            copy.setRegisterAddr(m.getRegisterAddr());
            copy.setRegisterType(m.getRegisterType());
            copy.setScale(m.getScale());
            copy.setCreateTime(LocalDateTime.now());
            registerMapMapper.insert(copy);
        }
        sunSpecPointMapService.copyVersionToProduct(parentId, versionNo, child.getId(), 1);

        ThingModelVersion first = new ThingModelVersion();
        first.setTenantId(currentTenantId());
        first.setProductId(child.getId());
        first.setVersionNo(1);
        first.setModelJson(source.getModelJson());
        first.setCompatNote("derived from product " + parentId + " v" + versionNo);
        first.setCreateTime(LocalDateTime.now());
        versionMapper.insert(first);
        log.info("thing model derived: parent={}/v{}, child={}", parentId, versionNo, child.getId());
        return child;
    }

    /** 一键导入：物模型 + 两套映射，发布为新版本。 */
    @Transactional
    public ThingModelVersion importModel(Long productId, ThingModelImportRequest req) {
        if (req == null || req.getModelJson() == null) {
            throw new BusinessException("导入内容不能为空");
        }
        List<String> issues = consistencyIssues(productId, req.getModelJson());
        if (!issues.isEmpty() && !req.isForce()) {
            throw new BusinessException("物模型一致性校验未通过（force 可跳过）: " + String.join("; ", issues));
        }
        ThingModelVersion version = publish(productId, req.getModelJson(), req.isForce());
        if (req.getRegisterMaps() != null) {
            saveRegisterMap(productId, req.getRegisterMaps());
        }
        sunSpecPointMapService.saveSunSpecMap(productId, req.getSunSpecMaps());
        return version;
    }

    /** 当前租户ID；上下文缺失时回退 1（兼容无登录态的内部调用） */
    private static Long currentTenantId() {
        Long t = com.energy.common.context.TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
