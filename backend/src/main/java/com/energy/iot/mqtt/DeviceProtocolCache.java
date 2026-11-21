package com.energy.iot.mqtt;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.support.CacheGeneration;
import com.energy.common.support.ClusterSignals;
import org.springframework.context.event.EventListener;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SN → 设备身份 正向缓存（M2.1/M2.2）：入站路由用，TTL 5 分钟防设备改配后路由不刷新。
 *
 * <p>与 TelemetryService 侧的「SN 合法性负缓存」职责不同：这边给协议路由供身份
 * （协议 + 产品ID，后者供 Modbus 物模型寄存器映射消费）。</p>
 *
 * <p>容量治理：未注册 SN 短负缓存 30 秒（SN 扫描攻击下每 SN 每 30 秒才打一次库，
 * 而非逐帧打库）；超限时按过期时间逐条驱逐而非整表 clear（整表清空会让
 * 热点 SN 瞬间全部回源打库）。</p>
 */
@Component
@RequiredArgsConstructor
public class DeviceProtocolCache {

    private static final int MAX_ENTRIES = 100_000;
    private static final Duration TTL = Duration.ofMinutes(5);
    /** 未注册 SN 负缓存 TTL */
    private static final Duration NEGATIVE_TTL = Duration.ofSeconds(30);

    /** 入站路由所需的设备身份最小集 */
    public record DeviceIdentity(String protocol, Long productId) {
    }

    private final DeviceInstanceMapper deviceInstanceMapper;

    private record Entry(DeviceIdentity identity, Instant expireAt) {
    }

    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    private final CacheGeneration generation = new CacheGeneration();

    boolean hasIec104Devices() {
        return deviceInstanceMapper.selectCount(new LambdaQueryWrapper<DeviceInstance>()
                .apply("LOWER(protocol) = {0}", "iec104")) > 0;
    }

    @EventListener
    public void onClusterEviction(ClusterSignals.Eviction eviction) {
        if (eviction.cache() == ClusterSignals.Cache.DEVICE) {
            generation.evict(() -> cache.remove(eviction.key()));
        }
    }

    /**
     * 查设备协议（未注册/未命中返回 null，调用方走报文自述协议兜底）。
     *
     * @param sn 设备序列号
     * @return 协议编码，未知为 null
     */
    public String protocolOf(String sn) {
        DeviceIdentity identity = identityOf(sn);
        return identity == null ? null : identity.protocol();
    }

    /**
     * 查设备身份（协议 + 产品ID）。
     *
     * @param sn 设备序列号
     * @return 身份；未注册 SN 返回 null（负缓存 30 秒内不再打库）
     */
    public DeviceIdentity identityOf(String sn) {
        if (sn == null || sn.isBlank()) {
            return null;
        }
        Instant now = Instant.now();
        Entry hit = cache.get(sn);
        if (hit != null) {
            if (now.isBefore(hit.expireAt())) {
                return hit.identity();
            }
            cache.remove(sn, hit);
        }
        long snapshot = generation.snapshot();
        DeviceInstance device = deviceInstanceMapper.selectOne(
                new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSn, sn).last("LIMIT 1"));
        DeviceIdentity identity = device == null ? null : new DeviceIdentity(device.getProtocol(), device.getProductId());
        Entry fresh = new Entry(identity, now.plus(identity == null ? NEGATIVE_TTL : TTL));
        generation.storeIfCurrent(snapshot, () -> {
            if (cache.size() >= MAX_ENTRIES) {
                evictExpired(now);
            }
            if (cache.size() < MAX_ENTRIES || cache.containsKey(sn)) {
                cache.put(sn, fresh);
            }
        });
        return identity;
    }

    /** 逐条驱逐过期项（含负缓存项），保住未过期的热点 SN 免于整表回源 */
    private void evictExpired(Instant now) {
        cache.entrySet().removeIf(e -> !now.isBefore(e.getValue().expireAt()));
    }
}
