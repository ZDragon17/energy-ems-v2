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
 * SN → 协议 正向缓存（M2.1）：入站路由用，TTL 5 分钟防设备改配后路由不刷新。
 *
 * <p>与 TelemetryService 侧的「SN 合法性负缓存」职责不同：那边防无效 SN
 * 打库，这边给协议路由供身份。容量上限防 SN 扫描攻击撑爆内存，超限整表
 * 清空重载（简单粗暴但安全，遥测场景重建成本可接受）。</p>
 */
@Component
@RequiredArgsConstructor
public class DeviceProtocolCache {

    private static final int MAX_ENTRIES = 100_000;
    private static final Duration TTL = Duration.ofMinutes(5);

    private final DeviceInstanceMapper deviceInstanceMapper;

    private record Entry(String protocol, Instant expireAt) {
    }

    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    /**
     * 查设备协议（未注册/未命中返回 null，调用方走报文自述协议兜底）。
     *
     * @param sn 设备序列号
     * @return 协议编码，未知为 null
     */
    public String protocolOf(String sn) {
        if (sn == null || sn.isBlank()) {
            return null;
        }
        Entry hit = cache.get(sn);
        if (hit != null) {
            return Instant.now().isBefore(hit.expireAt()) ? hit.protocol() : null;
        }
        DeviceInstance device = deviceInstanceMapper.selectOne(
                new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getSn, sn).last("LIMIT 1"));
        if (device == null) {
            // 未注册 SN 不缓存（区别于已注册但协议为 null），下次报文再查
            return null;
        }
        if (cache.size() > MAX_ENTRIES) {
            cache.clear();
        }
        cache.put(sn, new Entry(device.getProtocol(), Instant.now().plus(TTL)));
        return device.getProtocol();
    }
}
