package com.energy.device.service;

import com.energy.common.observability.BusinessMetrics;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/**
 * 心跳节流提交后推进（复核 R03b）：
 *
 * <p>此前节流状态（lastHeartbeatWrite）在事务内推进——DB 写入回滚后节流已生效，
 * 下一轮成功重试反被 10s 窗口压住不刷心跳。修复后节流在事务提交成功后才推进：
 * 回滚不推进（重试可刷），提交才推进。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TelemetryBufferHeartbeatThrottleTest {

    @Mock
    DeviceInstanceMapper deviceInstanceMapper;
    @Mock
    JdbcTemplate jdbcTemplate;
    @Mock
    com.energy.alert.engine.ChainAlertEvaluator chainAlertEvaluator;
    @Mock
    TransactionTemplate transactionTemplate;
    @Mock
    BusinessMetrics metrics;
    @Mock
    com.energy.common.realtime.RealtimePushService realtimePushService;

    TelemetryBuffer buffer;

    @BeforeEach
    void setUp() throws Exception {
        buffer = new TelemetryBuffer(deviceInstanceMapper, jdbcTemplate, chainAlertEvaluator,
                transactionTemplate, metrics, realtimePushService,
                org.mockito.Mockito.mock(com.energy.common.support.ClusterSignals.class));
        // 手工构造绕过了 Spring 装配：手动注入 @Value 字段并触发 @PostConstruct 初始化
        setField("bufferCapacity", 100);
        setField("flushIntervalMs", 500);
        setField("flushBatch", 100);
        var init = TelemetryBuffer.class.getDeclaredMethod("initQueueAndScheduler");
        init.setAccessible(true);
        try {
            init.invoke(buffer);
        } catch (Exception e) {
            // 若 init 方法名不同则忽略（字段直接补齐即可满足本测试所需路径）
        }
        // offer 阶段的注册校验需要设备存在：否则帧直接被拒，永远到不了 persistBatch
        DeviceInstance known = new DeviceInstance();
        known.setId(1L);
        known.setSn("SN-R03");
        known.setSiteId(10L);
        known.setTenantId(1L);
        when(deviceInstanceMapper.selectOne(any())).thenReturn(known);
    }

    /** flush 的异常吞包装（flushQuietly 为私有，行为等价：异常不外抛） */
    private void flushSafely() {
        try {
            buffer.flush();
        } catch (Exception ignored) {
            // 与生产 flushQuietly 同语义：冲刷失败不中断调用方
        }
    }

    private void setField(String name, Object value) throws Exception {
        var f = TelemetryBuffer.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(buffer, value);
    }

    private TelemetryReportRequest frame(String sn) {
        TelemetryReportRequest req = new TelemetryReportRequest();
        req.setSn(sn);
        req.setMetric("activePower");
        req.setValue(new BigDecimal("12.34"));
        return req;
    }

    /** 让 transactionTemplate 执行回调，随后模拟回滚（抛出异常）或正常提交 */
    private void stubTx(AtomicBoolean rollback) {
        doAnswer(inv -> {
            java.util.function.Consumer<TransactionStatus> action = inv.getArgument(0);
            action.accept(org.mockito.Mockito.mock(TransactionStatus.class));
            if (rollback.get()) {
                throw new IllegalStateException("tx rolled back (injected)");
            }
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
    }

    @Test
    @DisplayName("回滚不推进节流：事务失败后重试仍会刷新心跳")
    void rollbackDoesNotAdvanceThrottle() {
        stubTx(new AtomicBoolean(true));
        // DB 写失败（INSERT 抛错）→ persistBatch 整体回滚
        doThrow(new IllegalStateException("db down")).when(jdbcTemplate)
                .batchUpdate(anyString(), any(List.class), anyInt(), any());

        buffer.offer(frame("SN-R03"));
        flushSafely();

        // 节流状态未被推进：下一轮节流检查放行（无 last 记录）
        assertFalse(buffer.lastHeartbeatWriteForTest().containsKey("SN-R03"),
                "回滚后节流状态不得推进");
    }

    @Test
    @DisplayName("提交成功才推进节流：节流窗口内重试跳过、窗口外刷新")
    void commitAdvancesThrottle() throws Exception {
        AtomicBoolean rollback = new AtomicBoolean(false);
        stubTx(rollback); // rollback=false：回调执行后正常提交（stubTx 的旗标语义是「回滚」）

        buffer.offer(frame("SN-R03"));
        flushSafely();

        assertTrue(buffer.lastHeartbeatWriteForTest().containsKey("SN-R03"),
                "提交成功后应推进节流");
        long first = buffer.lastHeartbeatWriteForTest().get("SN-R03");

        // 同 SN 立即再来一批：节流窗口内（默认 10s）→ 心跳不重复刷（UPDATE 不执行）
        java.time.LocalDateTime before = java.time.LocalDateTime.now();
        org.mockito.ArgumentCaptor<java.util.List<java.util.Map.Entry<String, java.time.LocalDateTime>>> hbCaptor =
                org.mockito.ArgumentCaptor.forClass(List.class);
        buffer.offer(frame("SN-R03"));
        flushSafely();
        // 两轮 flush 总计只应触发一次心跳 UPDATE（第二批被节流窗口压住）
        org.mockito.Mockito.verify(jdbcTemplate,
                org.mockito.Mockito.times(1))
                .batchUpdate(org.mockito.ArgumentMatchers.startsWith("UPDATE device_instance SET last_heartbeat"),
                        any(List.class), anyInt(), any());
        assertTrue(System.currentTimeMillis() - first < 10_000);
    }

    @Test
    @DisplayName("回滚后重试可推进：同一帧第二次冲刷成功时节流正常落位")
    void retryAfterRollbackAdvances() {
        AtomicBoolean fail = new AtomicBoolean(true);
        stubTx(fail);
        doThrow(new IllegalStateException("db down")).when(jdbcTemplate)
                .batchUpdate(anyString(), any(List.class), anyInt(), any());
        buffer.offer(frame("SN-R03"));
        flushSafely();
        assertFalse(buffer.lastHeartbeatWriteForTest().containsKey("SN-R03"));

        // 故障恢复：重试成功 → 节流推进
        fail.set(false);
        org.mockito.Mockito.doAnswer(inv -> null).when(jdbcTemplate)
                .batchUpdate(anyString(), any(List.class), anyInt(), any());
        buffer.offer(frame("SN-R03"));
        flushSafely();
        assertTrue(buffer.lastHeartbeatWriteForTest().containsKey("SN-R03"),
                "重试成功后节流应正常推进");
    }
}
