package com.energy.device.service;

import com.energy.alert.engine.ChainAlertEvaluator;
import com.energy.common.observability.BusinessMetrics;
import com.energy.common.realtime.RealtimePushService;
import com.energy.common.support.ClusterSignals;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ParameterizedPreparedStatementSetter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TelemetryBufferOverloadTest {

    @Mock private DeviceInstanceMapper devices;
    @Mock private JdbcTemplate jdbc;
    @Mock private TransactionTemplate transactions;
    @Mock private BusinessMetrics metrics;
    private final ArrayBlockingQueue<TelemetryReportRequest> queue = new ArrayBlockingQueue<>(2);
    private TelemetryBuffer buffer;

    @BeforeEach
    void setUp() {
        buffer = new TelemetryBuffer(devices, jdbc, mock(ChainAlertEvaluator.class), transactions, metrics,
                mock(RealtimePushService.class), mock(ClusterSignals.class));
        ReflectionTestUtils.setField(buffer, "queue", queue);
        ReflectionTestUtils.setField(buffer, "flushBatch", 2);
        ReflectionTestUtils.setField(buffer, "flushMaxBatches", 2);
        DeviceInstance device = new DeviceInstance();
        device.setId(7L);
        device.setSn("SN-OVL");
        device.setSiteId(10L);
        device.setTenantId(1L);
        when(devices.selectOne(any())).thenReturn(device);
    }

    @Test
    void fullQueueRejectsNewFrameAndRetainsAcknowledgedFrames() {
        var first = frame(1);
        var second = frame(2);
        var incoming = frame(3);
        assertTrue(buffer.offer(first));
        assertTrue(buffer.offer(second));

        assertEquals(TelemetryBuffer.OfferResult.DROPPED_QUEUE_FULL, buffer.offerWithStatus(incoming));
        assertEquals(List.of(first, second), List.copyOf(queue));
        assertEquals(1L, buffer.droppedFrames());
        verify(metrics).telemetryDropped();

        runTransactionCallbacks();
        buffer.flush();
        assertTrue(buffer.offer(incoming));
        verify(jdbc).batchUpdate(startsWith("INSERT INTO device_telemetry"), eq(List.of(first, second)), eq(2), any());
        assertEquals(List.of(incoming), List.copyOf(queue));
    }

    @Test
    void failedFlushRetainsAcknowledgedBatchWhenNewFramesFillTheQueue() {
        var first = frame(1);
        var second = frame(2);
        var third = frame(3);
        var fourth = frame(4);
        assertTrue(buffer.offer(first));
        assertTrue(buffer.offer(second));
        doAnswer(invocation -> {
            assertTrue(buffer.offer(third));
            assertTrue(buffer.offer(fourth));
            throw new DataAccessResourceFailureException("write failed");
        }).when(transactions).executeWithoutResult(any());

        buffer.flush();
        assertEquals(0L, buffer.droppedFrames());
        assertEquals(TelemetryBuffer.OfferResult.DROPPED_QUEUE_FULL, buffer.offerWithStatus(frame(5)));

        runTransactionCallbacks();
        buffer.flush();
        var writes = inOrder(jdbc);
        writes.verify(jdbc).batchUpdate(startsWith("INSERT INTO device_telemetry"),
                eq(List.of(first, second)), eq(2), any());
        writes.verify(jdbc).batchUpdate(startsWith("INSERT INTO device_telemetry"),
                eq(List.of(third, fourth)), eq(2), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void retriesDropLogAndRetainsRejectionsArrivingDuringTheWrite() throws Exception {
        var first = frame(1);
        var second = frame(2);
        var rejected = frame(3);
        rejected.setTs("2024-02-29T23:59:59.900");
        assertTrue(buffer.offer(first));
        assertTrue(buffer.offer(second));
        assertEquals(TelemetryBuffer.OfferResult.DROPPED_QUEUE_FULL, buffer.offerWithStatus(rejected));
        runTransactionCallbacks();
        List<PreparedStatement> committed = new ArrayList<>();
        doAnswer(invocation -> {
            throw new DataAccessResourceFailureException("first drop write failed");
        }).doAnswer(invocation -> {
            assertTrue(buffer.offer(first));
            assertTrue(buffer.offer(second));
            assertEquals(TelemetryBuffer.OfferResult.DROPPED_QUEUE_FULL, buffer.offerWithStatus(rejected));
            return captureDropWrite(invocation, committed);
        }).doAnswer(invocation -> captureDropWrite(invocation, committed))
                .when(jdbc).batchUpdate(startsWith("INSERT INTO telemetry_drop_log"), any(), eq(2), any());

        buffer.flush();
        buffer.flush();
        buffer.flush();
        assertEquals(2, committed.size());
        for (PreparedStatement statement : committed) {
            verify(statement).setLong(1, 10L);
            verify(statement).setDate(2, Date.valueOf("2024-02-29"));
            verify(statement).setLong(3, 1L);
        }
    }

    private static <T> int[][] captureDropWrite(org.mockito.invocation.InvocationOnMock invocation,
                                                List<PreparedStatement> committed) throws Exception {
        List<T> entries = invocation.getArgument(1);
        ParameterizedPreparedStatementSetter<T> setter = invocation.getArgument(3);
        for (T entry : entries) {
            PreparedStatement statement = mock(PreparedStatement.class);
            setter.setValues(statement, entry);
            committed.add(statement);
        }
        return new int[][]{{1}};
    }

    private void runTransactionCallbacks() {
        doAnswer(invocation -> {
            Consumer<TransactionStatus> callback = invocation.getArgument(0);
            callback.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactions).executeWithoutResult(any());
    }

    private static TelemetryReportRequest frame(long value) {
        var request = new TelemetryReportRequest();
        request.setSn("SN-OVL");
        request.setMetric("activePower");
        request.setValue(BigDecimal.valueOf(value));
        return request;
    }
}
