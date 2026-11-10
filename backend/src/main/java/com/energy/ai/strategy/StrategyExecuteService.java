package com.energy.ai.strategy;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.ai.strategy.mapper.DispatchStrategyMapper;
import com.energy.ai.strategy.mapper.StrategyModeMapper;
import com.energy.common.observability.BusinessMetrics;
import com.energy.device.entity.DeviceCommandLog;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceCommandLogMapper;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 策略执行引擎（dry-run 默认）：定时把 active 策略换算成「此刻应执行动作」并落审计日志。
 *
 * <p>动作计算：strategy_mode.params_schema 提供参数默认值，dispatch_strategy.params_json
 * 覆盖（覆盖优先）；谷充峰放类模式按当前小时命中 chargeHours/dischargeHours 得出
 * charge/discharge/idle 与功率百分比。</p>
 *
 * <p>dry-run 语义：只写 device_command_log（result=dryRun，params 记录动作与来源策略版本），
 * <b>不经协议层/网关真实下发</b>——本类不依赖 ProtocolRegistry/MqttOutboundGateway，
 * 结构上杜绝误发。切换真实下发时再接 DeviceCommandService。</p>
 *
 * <p>跳过策略：strategy_type=rl（模型执行路径未接入）；模式无时段参数
 * （DEMAND_PROTECTION/BACKUP_POWER/CHARGE_FIRST 需实时遥测决策，暂不产出动作）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StrategyExecuteService {

    /** 每 5 分钟一拍（与策略面板分钟级语义匹配，dry-run 日志量可控） */
    public static final String CRON_EVERY_5_MIN = "0 */5 * * * ?";

    private final DispatchStrategyMapper strategyMapper;
    private final StrategyModeMapper strategyModeMapper;
    private final DeviceCommandLogMapper commandLogMapper;
    private final ProductTemplateMapper productTemplateMapper;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final BusinessMetrics metrics;

    /** 执行开关：默认 false，验证期仅由测试/手动触发 */
    @Value("${energy.strategy.execute-enabled:false}")
    private boolean executeEnabled;

    /**
     * 定时入口：遍历全部 active 策略逐条执行，单条失败不中断其余站点。
     */
    @Scheduled(cron = CRON_EVERY_5_MIN)
    public void executeOnce() {
        if (!executeEnabled) {
            return;
        }
        List<DispatchStrategy> runnable = strategyMapper.selectList(new LambdaQueryWrapper<DispatchStrategy>()
                .in(DispatchStrategy::getStatus, "active", "canary"));
        Map<Long, DispatchStrategy> canaryBySite = latestCanaryBySite(runnable);
        int hour = LocalDateTime.now().getHour();
        for (DispatchStrategy strategy : runnable) {
            Predicate<DeviceInstance> owns = deviceFilter(strategy, canaryBySite.get(strategy.getSiteId()));
            if (owns == null) {
                continue;
            }
            try {
                executeOne(strategy, hour, owns);
                metrics.strategyExecuted();
            } catch (Exception e) {
                log.error("策略执行失败, strategyId={}, siteId={}", strategy.getId(), strategy.getSiteId(), e);
            }
        }
    }

    /** 每站只取版本号最大的 canary（同站并存多个 canary 时旧的不参与分流） */
    static Map<Long, DispatchStrategy> latestCanaryBySite(List<DispatchStrategy> runnable) {
        Map<Long, DispatchStrategy> result = new HashMap<>();
        for (DispatchStrategy s : runnable) {
            if ("canary".equals(s.getStatus())) {
                result.merge(s.getSiteId(), s, (a, b) -> versionOf(a) >= versionOf(b) ? a : b);
            }
        }
        return result;
    }

    /**
     * 灰度分流：canary 策略接管命中 hash(sn)%100 &lt; canaryPct 的 PCS，active 接管其余；
     * 与 StrategyService.canaryHit 同口径。返回 null 表示该策略本拍不执行（非本站最新 canary）。
     */
    static Predicate<DeviceInstance> deviceFilter(DispatchStrategy strategy, DispatchStrategy siteCanary) {
        if ("active".equals(strategy.getStatus())) {
            return siteCanary == null ? d -> true
                    : d -> !StrategyService.isCanaryHit(d.getSn(), pctOf(siteCanary));
        }
        if (strategy != siteCanary) {
            return null;
        }
        return d -> StrategyService.isCanaryHit(d.getSn(), pctOf(strategy));
    }

    private static int versionOf(DispatchStrategy s) {
        return s.getVersionNo() == null ? 0 : s.getVersionNo();
    }

    private static int pctOf(DispatchStrategy s) {
        return s.getCanaryPct() == null ? 0 : s.getCanaryPct();
    }

    /** 单策略执行（接管站点全部 PCS） */
    void executeOne(DispatchStrategy strategy, int hour) {
        executeOne(strategy, hour, d -> true);
    }

    /** 单策略执行：RL 跳过 → 字典/参数合并 → 动作计算 → dry-run 落日志（仅落 owns 命中的 PCS） */
    void executeOne(DispatchStrategy strategy, int hour, Predicate<DeviceInstance> owns) {
        if ("rl".equals(strategy.getStrategyType())) {
            metrics.strategySkipped("rl");
            log.info("RL 策略暂不走规则执行引擎, strategyId={}, siteId={}", strategy.getId(), strategy.getSiteId());
            return;
        }
        Map<String, Object> params = readParams(strategy.getParamsJson());
        String mode = params.get("mode") == null ? null : String.valueOf(params.get("mode"));
        if (mode == null) {
            metrics.strategySkipped("no-mode");
            log.warn("active 策略缺少 mode 参数, 跳过: strategyId={}", strategy.getId());
            return;
        }
        StrategyMode modeDef = strategyModeMapper.selectOne(new LambdaQueryWrapper<StrategyMode>()
                .eq(StrategyMode::getCode, mode)
                .eq(StrategyMode::getEnabled, 1));
        if (modeDef == null) {
            metrics.strategySkipped("mode-disabled");
            log.warn("策略模式不在字典中或已停用, 跳过: strategyId={}, mode={}", strategy.getId(), mode);
            return;
        }
        ResolvedAction action = resolveAction(mode, mergedParams(modeDef, strategy), hour);
        if (action == null) {
            metrics.strategySkipped("no-params");
            log.debug("模式无时段参数, 执行引擎暂不产出动作: strategyId={}, mode={}", strategy.getId(), mode);
            return;
        }
        writeDryRunLogs(strategy, mode, action, owns);
    }

    /**
     * 执行引擎视角的策略参数（离线评估复用，保证「评估的就是会执行的」）。
     *
     * <p>与 {@link #executeOne} 同口径：RL、缺 mode、模式不在字典或已停用的策略不会被执行，返回 null；
     * 其余返回模式与合并后的动作参数（是否含时段参数由调用方判断）。</p>
     */
    Executable executable(DispatchStrategy strategy) {
        if ("rl".equals(strategy.getStrategyType())) {
            return null;
        }
        Object mode = readParams(strategy.getParamsJson()).get("mode");
        if (mode == null) {
            return null;
        }
        StrategyMode modeDef = strategyModeMapper.selectOne(new LambdaQueryWrapper<StrategyMode>()
                .eq(StrategyMode::getCode, String.valueOf(mode))
                .eq(StrategyMode::getEnabled, 1));
        return modeDef == null ? null : new Executable(String.valueOf(mode), mergedParams(modeDef, strategy));
    }

    /**
     * 参数合并：strategy_mode.params_schema 默认值 ← dispatch_strategy.params_json 覆盖（覆盖优先）。
     * mode/deviceId 是 dispatch 写入的路由元数据，不参与动作参数。
     */
    Map<String, Object> mergedParams(StrategyMode modeDef, DispatchStrategy strategy) {
        Map<String, Object> merged = new LinkedHashMap<>(readParamsSafely(modeDef.getParamsSchema()));
        for (Map.Entry<String, Object> e : readParamsSafely(strategy.getParamsJson()).entrySet()) {
            if (!"mode".equals(e.getKey()) && !"deviceId".equals(e.getKey())) {
                merged.put(e.getKey(), e.getValue());
            }
        }
        return merged;
    }

    /**
     * 此刻应执行动作（纯函数，便于单测）。
     *
     * @return charge/discharge/idle + 功率百分比；模式无时段参数返回 null（跳过）
     */
    static ResolvedAction resolveAction(String mode, Map<String, Object> params, int hour) {
        List<Integer> chargeHours = intList(params.get("chargeHours"));
        List<Integer> dischargeHours = intList(params.get("dischargeHours"));
        if (chargeHours.isEmpty() && dischargeHours.isEmpty()) {
            return null;
        }
        if (chargeHours.contains(hour)) {
            return new ResolvedAction("charge", intParam(params, "chargePct", 80), mode);
        }
        if (dischargeHours.contains(hour)) {
            return new ResolvedAction("discharge", intParam(params, "dischargePct", 70), mode);
        }
        return new ResolvedAction("idle", 0, mode);
    }

    /** dry-run 落审计日志：站点每台 PCS 一条，不经协议层真实下发 */
    private void writeDryRunLogs(DispatchStrategy strategy, String mode, ResolvedAction action,
                                 Predicate<DeviceInstance> owns) {
        List<Long> pcsProductIds = productTemplateMapper.selectList(new LambdaQueryWrapper<ProductTemplate>()
                        .eq(ProductTemplate::getCategory, "pcs"))
                .stream().map(ProductTemplate::getId).toList();
        if (pcsProductIds.isEmpty()) {
            metrics.strategySkipped("no-pcs");
            log.warn("无 PCS 产品模板, 策略动作无落点: strategyId={}, siteId={}", strategy.getId(), strategy.getSiteId());
            return;
        }
        List<DeviceInstance> pcsDevices = deviceInstanceMapper.selectList(new LambdaQueryWrapper<DeviceInstance>()
                .eq(DeviceInstance::getSiteId, strategy.getSiteId())
                .in(DeviceInstance::getProductId, pcsProductIds)
                .eq(DeviceInstance::getDeleted, 0))
                .stream().filter(owns).toList();
        for (DeviceInstance device : pcsDevices) {
            DeviceCommandLog cmdLog = new DeviceCommandLog();
            cmdLog.setDeviceId(device.getId());
            cmdLog.setTenantId(device.getTenantId());
            cmdLog.setFunctionCode("strategy.execute");
            cmdLog.setParams(toJson(new LinkedHashMap<String, Object>() {
                {
                    put("action", action.action());
                    put("powerPct", action.powerPct());
                    put("mode", mode);
                    put("strategyId", strategy.getId());
                    put("versionNo", strategy.getVersionNo());
                    put("dryRun", true);
                }
            }));
            // result=dryRun：非 success/failed/pending 语义，如实标注演练性质
            cmdLog.setResult("dryRun");
            // 定时调度无登录用户，operatorId 保持 null
            commandLogMapper.insert(cmdLog);
            metrics.strategyAction(action.action());
        }
        log.info("策略 dry-run 执行完成: strategyId={}, siteId={}, mode={}, action={}, pcs={}",
                strategy.getId(), strategy.getSiteId(), mode, action.action(), pcsDevices.size());
    }

    private String toJson(Map<String, Object> params) {
        try {
            return objectMapper.writeValueAsString(params);
        } catch (Exception e) {
            // 序列化失败宁可空参数也不中断本站点其余设备
            log.warn("策略动作参数序列化失败: {}", e.getMessage());
            return "{}";
        }
    }

    /** params_json → Map；坏 JSON 返回空 Map（执行引擎不因脏参数中断） */
    private Map<String, Object> readParamsSafely(String paramsJson) {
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

    private Map<String, Object> readParams(String paramsJson) {
        return readParamsSafely(paramsJson);
    }

    @SuppressWarnings("unchecked")
    private static List<Integer> intList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        return list.stream()
                .map(v -> v instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(v)))
                .toList();
    }

    private static int intParam(Map<String, Object> params, String key, int defaultVal) {
        Object v = params.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return v == null ? defaultVal : Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    /** 计算结果：动作 + 功率百分比 */
    record ResolvedAction(String action, int powerPct, String mode) {
    }

    /** 可执行策略：模式编码 + 合并后的动作参数 */
    record Executable(String mode, Map<String, Object> params) {
    }
}
