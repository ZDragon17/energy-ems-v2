package com.energy.device.thingmodel;

import com.energy.common.exception.BusinessException;
import com.energy.device.thingmodel.mapper.ThingRegisterMapMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 产品寄存器映射缓存（M2.2）：Modbus 编解码每帧查询的读路径，
 * TTL 5 分钟防映射改动后不刷新，容量上限防产品ID扫描撑爆内存。
 */
@Component
@RequiredArgsConstructor
public class RegisterMapCache {

    private static final int MAX_ENTRIES = 10_000;
    private static final Duration TTL = Duration.ofMinutes(5);

    private final ThingRegisterMapMapper mapper;

    /**
     * 单指标的解码契约：寄存器地址 + 缩放系数 + 寄存器类型。
     *
     * <p>registerType 兼容两类取值：legacy 语义 holding/input（寄存器区，
     * 按无符号 16 位解码）；数据类型语义 int16/uint16/int32/uint32/float32，
     * 32 位类型按 2 寄存器（大端高字在前）解码。</p>
     */
    public record RegisterDef(String metric, int registerAddr, int scale, String registerType) {
    }

    private record Entry(List<RegisterDef> defs, Instant expireAt) {
    }

    private final Map<Long, Entry> cache = new ConcurrentHashMap<>();

    /**
     * 产品寄存器映射（未配置返回空列表，codec 回落内置占位映射）。
     *
     * @param productId 产品模板ID
     * @return 映射定义列表
     */
    public List<RegisterDef> byProduct(Long productId) {
        if (productId == null) {
            return List.of();
        }
        Entry hit = cache.get(productId);
        if (hit != null) {
            if (Instant.now().isBefore(hit.expireAt())) {
                return hit.defs();
            }
            cache.remove(productId);
        }
        List<ThingRegisterMap> rows = mapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ThingRegisterMap>()
                        .eq(ThingRegisterMap::getProductId, productId));
        List<RegisterDef> defs = rows.stream()
                .map(r -> new RegisterDef(r.getMetric(), r.getRegisterAddr(), r.getScale(),
                        r.getRegisterType()))
                .toList();
        if (cache.size() > MAX_ENTRIES) {
            cache.clear();
        }
        cache.put(productId, new Entry(defs, Instant.now().plus(TTL)));
        return defs;
    }

    /** 测试/管理端主动失效 */
    public void evict(Long productId) {
        if (productId != null) {
            cache.remove(productId);
        }
    }
}
