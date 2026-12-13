package com.energy.device.thingmodel;

import com.energy.common.support.CacheGeneration;
import com.energy.common.support.ClusterSignals;
import com.energy.device.thingmodel.mapper.ThingModelVersionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 统一物模型读门面：把"物模型属性短码 + 两套点位映射"收口到一个入口。
 *
 * <p>设备端紧凑上报只传 {@code code}，云端按产品查短码表还原 metric；
 * 点位映射按协议分列返回，codec 与导入校验共用同一口径。短码来自最新发布的
 * 物模型快照 property.code，未定义 code 的属性以其 metric 作为短码。</p>
 */
@Component
@RequiredArgsConstructor
public class ThingPointMapFacade {

    /** 点位来源协议 */
    public enum Source { MODBUS, SUNSPEC, OCPP }

    /** 统一点位定义 */
    public record PointDef(String metric, String shortCode, Source source,
                           Integer registerAddr, Integer scale, String registerType,
                           Integer modelId, String pointName, Integer unitScale) {
    }

    private static final int MAX_ENTRIES = 10_000;
    private static final Duration TTL = Duration.ofMinutes(5);

    private final ThingModelVersionMapper versionMapper;
    private final RegisterMapCache registerMapCache;
    private final SunSpecPointMapCache sunSpecPointMapCache;
    private final ObjectMapper objectMapper;
    private final ClusterSignals clusterSignals;

    private record Entry(Map<String, String> shortCodes, Instant expireAt) {
    }

    private final Map<Long, Entry> cache = new ConcurrentHashMap<>();
    private final CacheGeneration generation = new CacheGeneration();

    /**
     * 产品短码 → metric 映射（最新发布的物模型版本）。
     * 未发布物模型返回空表；调用方必须按空表 fail-closed，不能回落猜测。
     */
    public Map<String, String> shortCodeMap(Long productId) {
        if (productId == null) {
            return Map.of();
        }
        Instant now = Instant.now();
        Entry hit = cache.get(productId);
        if (hit != null && now.isBefore(hit.expireAt())) {
            return hit.shortCodes();
        }
        long snapshot = generation.snapshot();
        Map<String, String> codes = loadShortCodes(productId);
        generation.storeIfCurrent(snapshot, () -> {
            if (cache.size() >= MAX_ENTRIES && !cache.containsKey(productId)) {
                cache.clear();
            }
            cache.put(productId, new Entry(codes, now.plus(TTL)));
        });
        return codes;
    }

    /** 短码还原 metric；未知短码返回 null（调用方按丢弃处理）。 */
    public String metricOf(Long productId, String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        return shortCodeMap(productId).get(code);
    }

    /** 统一点位列表：Modbus 寄存器 + SunSpec 模型点位。 */
    public List<PointDef> pointsOf(Long productId) {
        java.util.List<PointDef> out = new java.util.ArrayList<>();
        for (RegisterMapCache.RegisterDef d : registerMapCache.byProduct(productId)) {
            out.add(new PointDef(d.metric(), d.metric(), Source.MODBUS,
                    d.registerAddr(), d.scale(), d.registerType(), null, null, null));
        }
        for (SunSpecPointMapCache.PointMapDef d : sunSpecPointMapCache.byProduct(productId)) {
            out.add(new PointDef(d.metric(), d.metric(), Source.SUNSPEC,
                    null, null, null, d.modelId(), d.pointName(), d.unitScale()));
        }
        return out;
    }

    private Map<String, String> loadShortCodes(Long productId) {
        ThingModelVersion version = versionMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ThingModelVersion>()
                        .eq(ThingModelVersion::getProductId, productId)
                        .orderByDesc(ThingModelVersion::getVersionNo)
                        .last("LIMIT 1"));
        if (version == null || version.getModelJson() == null) {
            return Map.of();
        }
        try {
            JsonNode root = objectMapper.readTree(version.getModelJson());
            JsonNode props = root.get("properties");
            if (props == null || !props.isArray()) {
                return Map.of();
            }
            Map<String, String> codes = new LinkedHashMap<>();
            for (JsonNode p : props) {
                String metric = p.hasNonNull("metric") ? p.get("metric").asText() : null;
                if (metric == null || metric.isBlank()) {
                    continue;
                }
                String code = p.hasNonNull("code") ? p.get("code").asText() : metric;
                if (code != null && !code.isBlank()) {
                    // 先定义优先；重复短码在发布一致性校验里已拦，运行时保留首条
                    codes.putIfAbsent(code, metric);
                }
            }
            return Map.copyOf(codes);
        } catch (Exception e) {
            // 历史快照损坏按"无短码表"处理，设备紧凑上报会 fail-closed，不会猜错指标
            return Map.of();
        }
    }

    @EventListener
    public void onClusterEviction(ClusterSignals.Eviction eviction) {
        if (eviction.cache() == ClusterSignals.Cache.REGISTER_MAP) {
            evict(Long.valueOf(eviction.key()));
        }
    }

    /** 物模型发布后失效短码缓存（提交后通知） */
    public void evict(Long productId) {
        if (productId != null) {
            generation.evict(() -> cache.remove(productId));
        }
    }
}
