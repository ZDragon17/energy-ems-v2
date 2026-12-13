package com.energy.ai.strategy;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.ai.strategy.mapper.DispatchStrategyMapper;
import com.energy.ai.strategy.mapper.StrategyEvaluationMapper;
import com.energy.ai.strategy.mapper.StrategyModeMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.service.DeviceInstanceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 策略服务（M4.4）：版本化 + 灰度发布 + 回滚 + 离线评估。
 *
 * <p>生命周期：draft → canary（灰度 %）→ active（全量，旧 active 自动 retired）→ retired。
 * 同站点同时至多一个 active；回滚 = 重新激活指定历史版本。
 * 离线评估：窗口内策略套利 vs 基线套利（现行 active 策略口径），
 * 改善 &gt;0 才允许 canary 推进（评估数据不足时人审豁免）。</p>
 *
 * <p>RL 策略：strategy_type=rl 预留——Gym 兼容环境/在线 A/B 属数据积累后
 * 二期（PLAN 风险表：冷启动数据不足，先规则后 RL）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StrategyService {

    private final DispatchStrategyMapper strategyMapper;
    private final StrategyEvaluationMapper evaluationMapper;
    private final StrategyModeMapper strategyModeMapper;
    private final DeviceInstanceService deviceInstanceService;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    private static final Set<String> VALID_STATUS = Set.of("draft", "canary", "active", "retired");

    /**
     * 策略下发：对站点级运行模式的一次性全量发布。
     *
     * <p>前端面板模式落 dispatch_strategy（paramsJson 记 mode/deviceId），
     * 走完整生命周期 draft → canary(99%) → active——下发即全量发布，
     * 同站旧 active 自动 retired；设备/站点可见性校验前置。
     * mode 白名单来自 strategy_mode 字典表（V14），未知/停用模式拒绝。</p>
     *
     * @param deviceId 目标设备（取其站点）
     * @param mode     模式编码（strategy_mode.code）
     * @return 全量发布后的策略版本
     */
    @Transactional
    public DispatchStrategy dispatch(Long deviceId, String mode) {
        String name = resolveMode(mode).getName();
        DeviceInstance device = deviceInstanceService.getById(deviceId);
        if (device == null) {
            throw new BusinessException(404, "设备不存在: " + deviceId);
        }
        TenantContext.assertSiteVisible(device.getSiteId());
        // canary 上限 99，下发即全量故经 99% 过渡一步到位（同事务内完成，不落中间态）
        DispatchStrategy draft = create(device.getSiteId(), name, "rule",
                "{\"mode\":\"" + mode + "\",\"deviceId\":" + deviceId + "}");
        toCanary(draft.getId(), 99);
        return activate(draft.getId());
    }

    /**
     * 创建新版本策略（draft）。
     *
     * @param siteId 站点
     * @param name   策略名
     * @param type   rule / rl
     * @param paramsJson 参数 JSON
     * @return 新策略
     */
    @Transactional
    public DispatchStrategy create(Long siteId, String name, String type, String paramsJson) {
        int nextVersion = strategyMapper.selectList(
                        new LambdaQueryWrapper<DispatchStrategy>()
                                .eq(DispatchStrategy::getSiteId, siteId))
                .stream().mapToInt(DispatchStrategy::getVersionNo).max().orElse(0) + 1;
        DispatchStrategy s = new DispatchStrategy();
        s.setSiteId(siteId);
        s.setTenantId(currentTenantId());
        s.setName(name);
        s.setVersionNo(nextVersion);
        s.setStrategyType(type == null ? "rule" : type);
        s.setParamsJson(paramsJson == null ? "{}" : paramsJson);
        s.setStatus("draft");
        s.setCanaryPct(0);
        strategyMapper.insert(s);
        return s;
    }

    /**
     * 灰度推进：draft → canary（设灰度比例）。
     *
     * @param strategyId 策略ID
     * @param canaryPct  灰度百分比 1-99
     * @return 更新后策略
     */
    @Transactional
    public DispatchStrategy toCanary(Long strategyId, int canaryPct) {
        DispatchStrategy s = mustGet(strategyId);
        if (!"draft".equals(s.getStatus()) && !"canary".equals(s.getStatus())) {
            throw new BusinessException(409, "仅 draft/canary 可调灰度, 当前: " + s.getStatus());
        }
        if (canaryPct < 1 || canaryPct > 99) {
            throw new BusinessException("灰度比例须在 1-99");
        }
        s.setStatus("canary");
        s.setCanaryPct(canaryPct);
        touch(s);
        strategyMapper.updateById(s);
        return s;
    }

    /**
     * 全量发布：canary → active，同站旧 active 自动 retired。
     *
     * @param strategyId 策略ID
     * @return 更新后策略
     */
    @Transactional
    public DispatchStrategy activate(Long strategyId) {
        DispatchStrategy s = mustGet(strategyId);
        if (!"canary".equals(s.getStatus()) && !"active".equals(s.getStatus())) {
            throw new BusinessException(409, "仅 canary 可全量发布, 当前: " + s.getStatus());
        }
        // 旧 active 退位
        strategyMapper.selectList(new LambdaQueryWrapper<DispatchStrategy>()
                        .eq(DispatchStrategy::getSiteId, s.getSiteId())
                        .eq(DispatchStrategy::getStatus, "active"))
                .forEach(old -> {
                    old.setStatus("retired");
                    touch(old);
                    strategyMapper.updateById(old);
                });
        s.setStatus("active");
        s.setCanaryPct(100);
        touch(s);
        strategyMapper.updateById(s);
        return s;
    }

    /**
     * 回滚：重新激活历史版本（其状态转 active，现行 active 退位）。
     *
     * @param strategyId 要回滚到的策略ID
     * @return 更新后策略
     */
    @Transactional
    public DispatchStrategy rollbackTo(Long strategyId) {
        DispatchStrategy s = mustGet(strategyId);
        if ("retired".equals(s.getStatus()) || "draft".equals(s.getStatus())) {
            // retired/draft 允许直接接管——回滚本质是换 active
            s.setStatus("canary"); // 借道 canary → activate 复用退位逻辑
            strategyMapper.updateById(s);
        }
        return activate(strategyId);
    }

    /**
     * 离线评估：窗口内两策略口径套利对比（结果落库，供决策）。
     *
     * <p>兼容旧口径：窗口按半开区间 [windowStart, windowEnd) 计天数（end − start）；
     * strategy_evaluation 无基线列，baselineId 不落库。新代码请用显式 sampleDays + detailJson 的重载
     * （调度任务按闭区间 N 天并把基线标识写进 detailJson）。</p>
     *
     * @param strategyId  被评估策略
     * @param baselineId  基线策略（现行 active；仅调用方语义，不落库）
     * @param windowStart 窗口起（含）
     * @param windowEnd   窗口止（不含）
     * @param baselineArbitrage 基线窗口套利（由调用方按遥测实算传入）
     * @param strategyArbitrage 评估策略窗口套利（回放实算）
     * @return 评估记录
     * @deprecated 用 {@link #evaluate(Long, LocalDate, LocalDate, int, BigDecimal, BigDecimal, String)}
     */
    @Deprecated
    @Transactional
    public StrategyEvaluation evaluate(Long strategyId, Long baselineId,
                                       LocalDate windowStart, LocalDate windowEnd,
                                       BigDecimal baselineArbitrage, BigDecimal strategyArbitrage) {
        return evaluate(strategyId, windowStart, windowEnd,
                (int) (windowEnd.toEpochDay() - windowStart.toEpochDay()),
                baselineArbitrage, strategyArbitrage, null);
    }

    /**
     * 离线评估落库（明细随行，单条 INSERT 原子写入）。
     *
     * @param strategyId        被评估策略
     * @param windowStart       窗口起
     * @param windowEnd         窗口止
     * @param sampleDays        窗口天数（由调用方按窗口口径给出，如闭区间 [start, end] 为 end − start + 1）
     * @param baselineArbitrage 基线窗口套利（须 &gt; 0，改善比例以它为分母）
     * @param strategyArbitrage 评估策略窗口套利（可为负）
     * @param detailJson        估算输入与口径假设（可为 null）
     * @return 评估记录
     */
    @Transactional
    public StrategyEvaluation evaluate(Long strategyId, LocalDate windowStart, LocalDate windowEnd,
                                       int sampleDays, BigDecimal baselineArbitrage,
                                       BigDecimal strategyArbitrage, String detailJson) {
        if (baselineArbitrage == null || strategyArbitrage == null
                || baselineArbitrage.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException("评估输入非法（基线套利须 > 0）");
        }
        StrategyEvaluation e = new StrategyEvaluation();
        e.setStrategyId(strategyId);
        e.setEvalWindowStart(windowStart);
        e.setEvalWindowEnd(windowEnd);
        e.setBaselineArbitrage(baselineArbitrage);
        e.setStrategyArbitrage(strategyArbitrage);
        e.setImprovementPct(strategyArbitrage.subtract(baselineArbitrage)
                .divide(baselineArbitrage, 4, RoundingMode.HALF_UP)
                .multiply(BigDecimal.valueOf(100)));
        e.setSampleDays(sampleDays);
        e.setDetailJson(detailJson);
        // V88：从明细提取输入指纹写入独立列，供唯一索引在 DB 层物理去重。
        // 明细由 Job 用 detail(fingerprint, ...) 构造，必含 inputFingerprint 字段。
        e.setInputFingerprint(extractFingerprint(detailJson));
        int inserted = evaluationMapper.insertIdempotent(e);
        // 双实例并发评估同一输入：唯一索引使后到者插入 0 行，返回 null 表示未落库。
        return inserted > 0 ? e : null;
    }

    /** 从审计明细 JSON 取 inputFingerprint；非法或无指纹返回 null（不进唯一索引）。 */
    private String extractFingerprint(String detailJson) {
        if (detailJson == null || detailJson.isBlank()) {
            return null;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode node =
                    new com.fasterxml.jackson.databind.ObjectMapper().readTree(detailJson);
            com.fasterxml.jackson.databind.JsonNode fp = node.get("inputFingerprint");
            return fp == null || fp.isNull() ? null : fp.asText();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 策略最近一次评估（调度去重用：输入未变化不重复落库）。
     *
     * @param strategyId 策略ID
     * @return 最近一条评估；无则 null
     */
    public StrategyEvaluation latestEvaluation(Long strategyId) {
        return evaluationMapper.selectOne(new LambdaQueryWrapper<StrategyEvaluation>()
                .eq(StrategyEvaluation::getStrategyId, strategyId)
                .orderByDesc(StrategyEvaluation::getCreateTime)
                .orderByDesc(StrategyEvaluation::getId)
                .last("LIMIT 1"));
    }

    /**
     * 站点策略评估历史（最近 N 条，按创建时间倒序）。
     *
     * @param siteId 站点
     * @param limit  返回条数上限
     * @return 评估记录列表
     */
    public List<StrategyEvaluation> evaluateHistory(Long siteId, int limit) {
        TenantContext.assertSiteVisible(siteId);
        List<Long> strategyIds = strategyMapper.selectList(new LambdaQueryWrapper<DispatchStrategy>()
                        .eq(DispatchStrategy::getSiteId, siteId))
                .stream().map(DispatchStrategy::getId).toList();
        if (strategyIds.isEmpty()) {
            return List.of();
        }
        return evaluationMapper.selectList(new LambdaQueryWrapper<StrategyEvaluation>()
                .in(StrategyEvaluation::getStrategyId, strategyIds)
                .orderByDesc(StrategyEvaluation::getCreateTime)
                .last("LIMIT " + Math.max(1, Math.min(limit, 100))));
    }

    /**
     * 站点当前 active 策略（无则 null，调用方回退内置规则）。
     *
     * @param siteId 站点
     * @return active 策略
     */
    public DispatchStrategy findActive(Long siteId) {
        return strategyMapper.selectOne(new LambdaQueryWrapper<DispatchStrategy>()
                .eq(DispatchStrategy::getSiteId, siteId)
                .eq(DispatchStrategy::getStatus, "active")
                .last("LIMIT 1"));
    }

    /** canary 是否命中（灰度分流：hash(sn) % 100 < canaryPct） */
    public boolean canaryHit(String sn, int canaryPct) {
        return isCanaryHit(sn, canaryPct);
    }

    /** 同 canaryHit 的静态版：执行引擎分流与此共用同一哈希口径，保证同一台设备始终落同一组 */
    public static boolean isCanaryHit(String sn, int canaryPct) {
        return Math.floorMod(sn.hashCode(), 100) < canaryPct;
    }

    /**
     * 模式字典校验：查 strategy_mode 表（code 唯一、enabled=1）。
     *
     * @param mode 模式编码
     * @return 字典行
     * @throws BusinessException 未知或已停用的模式
     */
    public StrategyMode resolveMode(String mode) {
        StrategyMode m = strategyModeMapper.selectOne(new LambdaQueryWrapper<StrategyMode>()
                .eq(StrategyMode::getCode, mode)
                .eq(StrategyMode::getEnabled, 1));
        if (m == null) {
            // 下发模式的字面量是客户端输入：未知/停用按 400 语义拒绝（R127 走查：此前 500）
            throw new BusinessException(400, "未知或已停用的策略模式: " + mode);
        }
        return m;
    }

    /**
     * 设备当前生效策略（策略面板回显用）。
     *
     * @param deviceId 设备ID（定位站点）
     * @return {mode, modeName, versionNo, status, canaryPct, updateTime}；站点无 active 返回 null
     */
    public Map<String, Object> currentForDevice(Long deviceId) {
        DeviceInstance device = deviceInstanceService.getById(deviceId);
        if (device == null) {
            throw new BusinessException(404, "设备不存在: " + deviceId);
        }
        TenantContext.assertSiteVisible(device.getSiteId());
        DispatchStrategy active = findActive(device.getSiteId());
        if (active == null) {
            return null;
        }
        // mode 记录在 params_json（dispatch 写入），坏 JSON 已在 readParams 兜底
        String mode = null;
        for (Map.Entry<String, Object> e : readParams(active.getParamsJson()).entrySet()) {
            if ("mode".equals(e.getKey())) {
                mode = String.valueOf(e.getValue());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("mode", mode);
        result.put("modeName", mode == null ? null : modeNameOf(mode));
        result.put("versionNo", active.getVersionNo());
        result.put("status", active.getStatus());
        result.put("canaryPct", active.getCanaryPct());
        result.put("updateTime", active.getUpdateTime());
        return result;
    }

    /** 模式中文名（字典命中取名，字典缺失退回 code 本身，不因字典脏数据 500） */
    private String modeNameOf(String code) {
        StrategyMode m = strategyModeMapper.selectOne(new LambdaQueryWrapper<StrategyMode>()
                .eq(StrategyMode::getCode, code));
        return m == null ? code : m.getName();
    }

    /**
     * params_json → Map；坏 JSON 返回空 Map（回显/执行引擎不因脏参数中断）。
     */
    public Map<String, Object> readParams(String paramsJson) {
        if (paramsJson == null || paramsJson.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(paramsJson,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {
                    });
        } catch (Exception e) {
            log.warn("params_json 解析失败, 按空参数处理: {}", e.getMessage());
            return Map.of();
        }
    }

    private DispatchStrategy mustGet(Long id) {
        DispatchStrategy s = strategyMapper.selectById(id);
        if (s == null) {
            throw new BusinessException(404, "策略不存在: " + id);
        }
        return s;
    }

    private void touch(DispatchStrategy s) {
        s.setUpdateTime(java.time.LocalDateTime.now());
    }

    /** 校验状态字面量（导入/外部调用防御） */
    public static boolean isValidStatus(String status) {
        return VALID_STATUS.contains(status);
    }

    /** 当前租户（未登录/系统调度上下文兜底默认租户，与 ManualMeterService 等同口径） */
    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
