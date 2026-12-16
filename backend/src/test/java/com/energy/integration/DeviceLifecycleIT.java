package com.energy.integration;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.iot.auth.DeviceApiKey;
import com.energy.iot.auth.DeviceApiKeyService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M2 设备生命周期回归：API-Key（签发→校验→轮换→吊销）。
 * 影子与 OTA 回归已随死代码清理移除（device_shadow / firmware / ota_task* 表于 V16 删除，
 * 对应服务无生产调用方，见 TECH-DEBT.md）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class DeviceLifecycleIT extends AbstractIT {

    @Autowired
    private DeviceApiKeyService apiKeyService;

    /**
     * API-Key：签发（明文仅一次）→ 校验命中 → 轮换（旧失效新生效）→ 吊销。
     */
    @Test
    void apiKeyLifecycle() {
        // assertTenantOwns fail-closed（P2-1）：非 web 上下文须显式携带租户身份
        com.energy.common.context.TenantContext.setTenantId(1L);
        try {
            runApiKeyLifecycle();
        } finally {
            com.energy.common.context.TenantContext.clear();
        }
    }

    private void runApiKeyLifecycle() {
        Long deviceId = 203L; // 种子充电桩 1
        String plain = apiKeyService.issue(deviceId, 1L);
        assertTrue(plain.startsWith("ak_") && plain.length() == 35, "Key 形态 ak_+32");

        DeviceApiKey hit = apiKeyService.verify(plain);
        assertNotNull(hit, "签发后立即可校验");
        assertEquals(deviceId, hit.getDeviceId());
        assertTrue(!hit.getKeyHash().contains(plain), "库中只存哈希，不含明文");

        // 轮换
        String rotated = apiKeyService.rotate(hit.getId());
        assertNull(apiKeyService.verify(plain), "旧 Key 轮换后立即失效");
        DeviceApiKey newHit = apiKeyService.verify(rotated);
        assertNotNull(newHit, "新 Key 生效");

        // 吊销
        apiKeyService.revoke(newHit.getId());
        assertNull(apiKeyService.verify(rotated), "吊销后不可再验证");
    }

    @Test
    void concurrentRotationCreatesExactlyOneReplacement() throws Exception {
        long deviceId = 203L;
        String original = apiKeyService.issue(deviceId, 1L);
        DeviceApiKey key = apiKeyService.verify(original);
        String sn = jdbcTemplate.queryForObject("SELECT sn FROM device_instance WHERE id = ?", String.class, deviceId);
        CountDownLatch start = new CountDownLatch(1);
        Callable<String> rotate = () -> {
            start.await();
            TenantContext.setTenantId(1L);
            try {
                return apiKeyService.rotate(key.getId());
            } catch (BusinessException e) {
                assertEquals(404, e.getCode());
                return null;
            } finally {
                TenantContext.clear();
            }
        };
        try (var workers = Executors.newFixedThreadPool(2)) {
            var left = workers.submit(rotate);
            var right = workers.submit(rotate);
            start.countDown();
            String first = left.get(10, TimeUnit.SECONDS);
            String second = right.get(10, TimeUnit.SECONDS);
            assertTrue((first == null) ^ (second == null));
            String replacement = first == null ? second : first;
            assertTrue(apiKeyService.verifyForSn(replacement, sn));
            assertFalse(apiKeyService.verifyForSn(original, sn));
            TenantContext.setTenantId(1L);
            try {
                apiKeyService.revoke(apiKeyService.verify(replacement).getId());
            } finally {
                TenantContext.clear();
            }
        }
    }
}
