package com.energy.ai.strategy;

import com.energy.ai.strategy.DispatchStrategy;
import com.energy.ai.strategy.StrategyExecuteService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 灰度分流测试：canary 策略接管命中 hash(sn) 的 PCS，active 接管其余；同站旧 canary 不执行。
 */
class StrategyCanarySplitTest {

    private static DispatchStrategy strategy(long id, long siteId, String status, int version, Integer pct) {
        DispatchStrategy s = new DispatchStrategy();
        s.setId(id);
        s.setSiteId(siteId);
        s.setStatus(status);
        s.setVersionNo(version);
        s.setCanaryPct(pct);
        return s;
    }

    private static com.energy.device.entity.DeviceInstance device(String sn) {
        com.energy.device.entity.DeviceInstance d = new com.energy.device.entity.DeviceInstance();
        d.setSn(sn);
        return d;
    }

    @Test
    @DisplayName("同站只取版本号最大的 canary 参与分流")
    void should_pickLatestCanaryPerSite() {
        DispatchStrategy oldC = strategy(1, 100L, "canary", 3, 50);
        DispatchStrategy newC = strategy(2, 100L, "canary", 5, 50);
        DispatchStrategy active = strategy(3, 100L, "active", 2, null);
        DispatchStrategy otherSite = strategy(4, 200L, "canary", 1, 30);

        Map<Long, DispatchStrategy> bySite = StrategyExecuteService.latestCanaryBySite(
                List.of(oldC, newC, active, otherSite));

        assertEquals(newC, bySite.get(100L));
        assertEquals(otherSite, bySite.get(200L));
        assertEquals(2, bySite.size());
    }

    @Test
    @DisplayName("canary 命中的设备不进 active 的执行集（两边互斥不重叠不遗漏）")
    void should_splitDevices_betweenActiveAndCanary() {
        DispatchStrategy active = strategy(3, 100L, "active", 2, null);
        DispatchStrategy canary = strategy(2, 100L, "canary", 5, 50);

        Map<Long, DispatchStrategy> bySite = Map.of(100L, canary);
        Predicate<com.energy.device.entity.DeviceInstance> activeOwns =
                StrategyExecuteService.deviceFilter(active, canary);
        Predicate<com.energy.device.entity.DeviceInstance> canaryOwns =
                StrategyExecuteService.deviceFilter(canary, canary);

        int hit = 0;
        int total = 200;
        for (int i = 0; i < total; i++) {
            var d = device("PCS-" + i);
            boolean a = activeOwns.test(d);
            boolean c = canaryOwns.test(d);
            // 互斥且不遗漏：每台设备恰好归一边
            assertTrue(a ^ c, "device " + d.getSn() + " active=" + a + " canary=" + c);
            if (c) {
                hit++;
            }
        }
        // hash 均匀性：200 台 50% 灰度应命中 100±30（宽松界防哈希偏斜误报）
        assertTrue(hit > 70 && hit < 130, "canary hit=" + hit);
    }

    @Test
    @DisplayName("非本站最新 canary：本拍不执行（返回 null）")
    void should_skipStaleCanary() {
        DispatchStrategy stale = strategy(1, 100L, "canary", 3, 50);
        DispatchStrategy latest = strategy(2, 100L, "canary", 5, 50);
        assertNull(StrategyExecuteService.deviceFilter(stale, latest));
        assertNotNull(StrategyExecuteService.deviceFilter(latest, latest));
    }

    @Test
    @DisplayName("无 canary 时 active 接管全部设备（与改造前行为一致）")
    void should_activeOwnAll_when_noCanary() {
        DispatchStrategy active = strategy(3, 100L, "active", 2, null);
        Predicate<com.energy.device.entity.DeviceInstance> owns =
                StrategyExecuteService.deviceFilter(active, null);
        assertTrue(owns.test(device("PCS-A")));
        assertTrue(owns.test(device("PCS-B")));
        assertFalse(!owns.test(device("PCS-C")));
    }

    @Test
    @DisplayName("canaryPct 缺省按 0 处理：全部设备归 active")
    void should_treatNullPctAsZero() {
        DispatchStrategy active = strategy(3, 100L, "active", 2, null);
        DispatchStrategy canaryNullPct = strategy(2, 100L, "canary", 5, null);
        Predicate<com.energy.device.entity.DeviceInstance> activeOwns =
                StrategyExecuteService.deviceFilter(active, canaryNullPct);
        assertTrue(activeOwns.test(device("PCS-A")));
    }
}
