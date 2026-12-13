package com.energy.device.thingmodel;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.support.CacheGeneration;
import com.energy.common.support.ClusterSignals;
import com.energy.device.thingmodel.mapper.SunSpecPointMapMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** SunSpec 点位映射缓存：每帧解码的读路径，TTL 5 分钟 + 集群提交后失效。 */
@Component
@RequiredArgsConstructor
public class SunSpecPointMapCache {

    private static final int MAX_ENTRIES = 10_000;
    private static final Duration TTL = Duration.ofMinutes(5);

    /** (模型ID, 官方点位名) → (项目 metric, 附加量纲倍率) */
    public record PointMapDef(int modelId, String pointName, String metric, int unitScale) {
    }

    private record Entry(List<PointMapDef> defs, Instant expireAt) {
    }

    private final SunSpecPointMapMapper mapper;
    private final Map<Long, Entry> cache = new ConcurrentHashMap<>();
    private final CacheGeneration generation = new CacheGeneration();

    /** 产品未配置时返回空列表，codec 回落内置默认映射。 */
    public List<PointMapDef> byProduct(Long productId) {
        if (productId == null) {
            return List.of();
        }
        Instant now = Instant.now();
        Entry hit = cache.get(productId);
        if (hit != null && now.isBefore(hit.expireAt())) {
            return hit.defs();
        }
        long snapshot = generation.snapshot();
        // V90：只读当前生效版本（MAX(version_no)），与物模型版本口径一致。
        List<SunSpecPointMap> rows = mapper.selectCurrent(productId);
        List<PointMapDef> defs = rows.stream()
                .map(r -> new PointMapDef(r.getModelId(), r.getPointName(), r.getMetric(),
                        r.getUnitScale() == null ? 0 : r.getUnitScale()))
                .toList();
        generation.storeIfCurrent(snapshot, () -> {
            if (cache.size() >= MAX_ENTRIES && !cache.containsKey(productId)) {
                cache.clear();
            }
            cache.put(productId, new Entry(defs, now.plus(TTL)));
        });
        return defs;
    }

    @EventListener
    public void onClusterEviction(ClusterSignals.Eviction eviction) {
        if (eviction.cache() == ClusterSignals.Cache.SUNSPEC_POINT_MAP) {
            evict(Long.valueOf(eviction.key()));
        }
    }

    public void evict(Long productId) {
        if (productId != null) {
            generation.evict(() -> cache.remove(productId));
        }
    }
}
