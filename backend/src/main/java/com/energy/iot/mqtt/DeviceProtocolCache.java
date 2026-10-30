package com.energy.iot.mqtt;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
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
 * <p>与 TelemetryService 侧的「SN 合法性负缓存」职责不同：那边防无效 SN
 * 打库，这边给协议路由供身份（协议 + 产品ID，后者供 Modbus 物模型寄存器
 * 映射消费）。容量上限防 SN 扫描攻击撑爆内存，超限整表清空重载。</p>
 */
@Component
@RequiredArgsConstructor
public class DeviceProtocolCache {

    private static final int MAX_ENTRIES = 100_000;
    private static final Duration TTL = Duration.ofMinutes(5);

    /** 入站路由所需的设备身份最小集 */
    public record DeviceIdentity(String protocol, Long productId) {
    }

    private final DeviceInstanceMapper deviceInstanceMapper;

    private record Entry(DeviceIdentity identity, Instant expireAt) {
    }

    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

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
     * @return 身份；未注册 SN 返回 null（不缓存，下次报文再查）
     */
    public DeviceIdentity identityOf(String sn) {
        if (sn == null || sn.isBlank()) {
            return null;
        }
        Entry hit = cache.get(sn);
        if (hit != null) {
            return Instant.now().isBefore(hit.expireAt()) ? hit.identity() : null;
        }
        DeviceInstance device = deviceInstanceMapper.selectOne(
                new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSn, sn).last("LIMIT 1"));
        if (device == null) {
            // 未注册 SN 不缓存（区别于已注册但协议为 null），下次报文再查
            return null;
        }
        DeviceIdentity identity = new DeviceIdentity(device.getProtocol(), device.getProductId());
        if (cache.size() > MAX_ENTRIES) {
            cache.clear();
        }
        cache.put(sn, new Entry(identity, Instant.now().plus(TTL)));
        return identity;
    }
}
