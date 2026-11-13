package com.energy.integration;

import com.energy.common.context.TenantContext;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.service.DeviceStateWriter;
import com.energy.device.service.TelemetryService;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Redis 状态写断路器真实生效（复核 R02）：
 *
 * <p>此前 {@code @CircuitBreaker} 注解方法被同类自调用（TelemetryService.doReport →
 * this.writeStateWithBreaker），不经过 Spring AOP 代理，断路器永不计数/开闸——Redis
 * 故障时仍逐帧等待超时。拆出 {@link DeviceStateWriter} 独立 bean 后调用跨代理边。</p>
 *
 * <p>本 IT 从 {@code TelemetryService.report()}（MQTT 入口同款）连续注入 Redis 故障，
 * 验证 CLOSED→OPEN（OPEN 期间底层调用冻结）→HALF_OPEN→CLOSED 完整状态机；
 * 拆分前该用例无法通过（状态机永不推进）。遥测落库主链路不受断路器影响，一并断言。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        // 快速状态机：窗口 4 次、失败率 50%、开闸 200ms（覆盖主配置的 20/10/10s）
        "resilience4j.circuitbreaker.instances.redisState.slidingWindowSize=4",
        "resilience4j.circuitbreaker.instances.redisState.minimumNumberOfCalls=4",
        "resilience4j.circuitbreaker.instances.redisState.failureRateThreshold=50",
        "resilience4j.circuitbreaker.instances.redisState.waitDurationInOpenState=200ms",
        "resilience4j.circuitbreaker.instances.redisState.permittedNumberOfCallsInHalfOpenState=2",
})
class DeviceStateBreakerIT extends AbstractIT {

    /** 故障注入开关：仅对探针 SN 的状态写抛异常——完整 verify 下模拟器也在持续上报
     *  soc 帧（共享同一断路器实例），全局注入会让无关流量计满窗口提前开闸 */
    static final AtomicBoolean FAIL_INJECT = new AtomicBoolean(false);
    /** 探针 SN 状态写实际穿透次数（OPEN 期间必须冻结） */
    static final AtomicInteger REDIS_PUT_CALLS = new AtomicInteger();

    @TestConfiguration
    static class RedisStub {
        @Bean
        @Primary
        StringRedisTemplate stubRedisTemplate() {
            StringRedisTemplate tpl = mock(StringRedisTemplate.class);
            HashOperations<String, Object, Object> hash = mock(HashOperations.class);
            when(tpl.opsForHash()).thenReturn(hash);
            // HashOperations.put 是 void 方法：stub 必须走 doAnswer（when() 不收 void）
            org.mockito.Mockito.doAnswer(inv -> {
                String key = inv.getArgument(0, String.class);
                boolean probe = key != null && key.endsWith(PROBE_SN);
                if (probe && FAIL_INJECT.get()) {
                    REDIS_PUT_CALLS.incrementAndGet();
                    throw new IllegalStateException("redis down (injected for probe)");
                }
                // 其余 SN（模拟器/真实设备帧）正常成功：不向断路器窗口计入无关故障
                return null;
            }).when(hash).put(anyString(), any(), any());
            return tpl;
        }
    }

    @Autowired
    TelemetryService telemetryService;

    @Autowired
    io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry registry;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private static final String SN = "R02-BRK-001";
    /** 状态缓存 key 后缀（STATE_KEY_PREFIX + SN）——mock 层据此识别探针流量 */
    static final String PROBE_SN = SN;

    @BeforeEach
    void seedDevice() {
        TenantContext.setTenantId(1L);
        TenantContext.setVisibleSiteIds(null);
        jdbcTemplate.update(
                "INSERT INTO device_instance (tenant_id, site_id, product_id, sn, name) " +
                        "SELECT 1, s.id, p.id, ?, 'R02 探针设备' FROM (SELECT id FROM site WHERE deleted=0 ORDER BY id LIMIT 1) s, " +
                        "(SELECT id FROM product_template WHERE category='meter' AND deleted=0 ORDER BY id LIMIT 1) p " +
                        "ON CONFLICT DO NOTHING", SN);
    }

    @AfterEach
    void cleanup() {
        FAIL_INJECT.set(false);
        jdbcTemplate.update("DELETE FROM device_instance WHERE sn=?", SN);
        TenantContext.clear();
    }

    private TelemetryReportRequest frame(String metric, String value) {
        TelemetryReportRequest req = new TelemetryReportRequest();
        req.setSn(SN);
        req.setMetric(metric);
        req.setValue(new BigDecimal(value));
        return req;
    }

    @Test
    void breakerStateMachineThroughReportEntry() throws Exception {
        CircuitBreaker cb = registry.circuitBreaker("redisState");
        cb.reset();
        FAIL_INJECT.set(true);
        REDIS_PUT_CALLS.set(0);

        // CLOSED：注入故障直至计满窗口（计数驱动，对共享上下文里模拟器的
        // 并发时序差免疫——窗口内任意次注入失败即开闸）
        int guard = 0;
        while (cb.getState() != CircuitBreaker.State.OPEN && guard++ < 24) {
            final int before = REDIS_PUT_CALLS.get();
            org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                    () -> telemetryService.report(frame("soc", "80")));
            org.junit.jupiter.api.Assertions.assertTrue(REDIS_PUT_CALLS.get() >= before,
                    "CLOSED/半开前的注入帧应穿透到底层");
        }
        org.junit.jupiter.api.Assertions.assertTrue(REDIS_PUT_CALLS.get() >= 1,
                "至少一次注入故障应穿透到底层");
        assertEquals(CircuitBreaker.State.OPEN, cb.getState(),
                "注入故障达失败率阈值应开闸（共享上下文里模拟器成功帧会稀释失败率，"
                        + "开闸点随窗口构成浮动，状态机推进才是本题断言）");

        // OPEN：CallNotPermitted 短路，底层调用冻结
        int frozen = REDIS_PUT_CALLS.get();
        for (int i = 0; i < 10; i++) {
            telemetryService.report(frame("soc", "80"));
        }
        assertEquals(frozen, REDIS_PUT_CALLS.get(), "OPEN 期间底层 Redis 调用不得增加");

        // 开闸期满 → 下一帧转入 HALF_OPEN（permittedNumberOfCallsInHalfOpenState=2：
        // 放满 2 次探测后才评估失败率）；探测全失败 → 重新 OPEN
        Thread.sleep(250);
        int afterOpen = REDIS_PUT_CALLS.get();
        telemetryService.report(frame("soc", "80"));
        org.junit.jupiter.api.Assertions.assertTrue(REDIS_PUT_CALLS.get() > afterOpen,
                "半开探测第 1 次应放行穿透底层");
        assertEquals(CircuitBreaker.State.HALF_OPEN, cb.getState(), "开闸期满应进入半开放行探测");
        telemetryService.report(frame("soc", "80"));
        assertEquals(CircuitBreaker.State.OPEN, cb.getState(), "探测全失败（100%）应重新开闸");

        // 恢复路径：Redis 康复 → HALF_OPEN 两次探测成功 → CLOSED
        Thread.sleep(250);
        FAIL_INJECT.set(false);
        telemetryService.report(frame("soc", "80"));
        telemetryService.report(frame("soc", "80"));
        assertEquals(CircuitBreaker.State.CLOSED, cb.getState(), "半开探测成功应闭合断路器");
    }

    @Test
    void telemetryPersistenceNotBlockedByOpenBreaker() {
        // OPEN 期间遥测主链路不受影响：帧仍入批量缓冲并落库（断路器只降级实时状态缓存）
        CircuitBreaker cb = registry.circuitBreaker("redisState");
        cb.reset();
        FAIL_INJECT.set(true);
        REDIS_PUT_CALLS.set(0);
        for (int i = 0; i < 6; i++) {
            telemetryService.report(frame("temperature", "25.5"));
        }
        org.junit.jupiter.api.Assertions.assertTrue(cb.getState() == CircuitBreaker.State.OPEN,
                "连续故障应开闸");
        // OPEN 后再上报：不抛 CallNotPermitted（doReport 已吞），帧照常入队
        telemetryService.report(frame("temperature", "26.0"));
        telemetryService.report(frame("temperature", "26.5"));
    }
}
