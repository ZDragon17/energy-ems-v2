package com.energy.device.service;

import com.energy.common.exception.BusinessException;
import com.energy.common.spi.DeviceKeyVerifier;
import com.energy.common.observability.BusinessMetrics;
import com.energy.device.dto.TelemetryReportRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TelemetryService} 入口帧校验（毒帧闸门）单元测试。
 *
 * <p>P1 修复的回归防线：MQTT/Kafka 路径程序化构造 DTO 绕过 HTTP @Valid，
 * validateFrame 是唯一闸门——超长 metric / 非法字符集 / 超 NUMERIC(18,4) 整数位宽的
 * 帧必须 400 拒绝且<b>不进入缓冲</b>（否则批写炸批回灌，管道冻结丢帧）。</p>
 */
@ExtendWith(MockitoExtension.class)
class TelemetryServiceValidateFrameTest {

    @Mock
    private TelemetryBuffer telemetryBuffer;

    @Mock
    private DeviceStateWriter deviceStateWriter;

    @Mock
    private DeviceKeyVerifier deviceKeyVerifier;

    @Mock
    private BusinessMetrics metrics;

    private TelemetryService service() {
        return new TelemetryService(telemetryBuffer, deviceStateWriter, deviceKeyVerifier, metrics, null);
    }

    private TelemetryReportRequest frame(String sn, String metric, String value) {
        TelemetryReportRequest req = new TelemetryReportRequest();
        req.setSn(sn);
        req.setMetric(metric);
        req.setValue(new BigDecimal(value));
        return req;
    }

    @Test
    @DisplayName("超长 metric（>64）→ 400 且不入缓冲")
    void oversizedMetricRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service().report(frame("SN-1", "m".repeat(65), "1")));
        assertEquals(400, ex.getCode());
        verify(telemetryBuffer, never()).offer(any());
    }

    @Test
    @DisplayName("metric 非法字符集（SQL/路径注入面）→ 400")
    void illegalMetricCharsetRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service().report(frame("SN-1", "metric; DROP TABLE x", "1")));
        assertEquals(400, ex.getCode());
        verify(telemetryBuffer, never()).offer(any());
    }

    @Test
    @DisplayName("value 超 NUMERIC(18,4) 整数位宽（15 位整数）→ 400（批写必炸边界）")
    void oversizedValueRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service().report(frame("SN-1", "powerKw", "1".repeat(15))));
        assertEquals(400, ex.getCode());
        verify(telemetryBuffer, never()).offer(any());
    }

    @Test
    @DisplayName("超长 sn（>64）→ 400")
    void oversizedSnRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service().report(frame("S".repeat(65), "powerKw", "1")));
        assertEquals(400, ex.getCode());
    }

    @Test
    @DisplayName("空 metric → 400")
    void blankMetricRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service().report(frame("SN-1", "  ", "1")));
        assertEquals(400, ex.getCode());
    }

    @Test
    @DisplayName("边界值合法：14 位整数（NUMERIC(18,4) 上界）通过校验进入缓冲判定")
    void fourteenDigitValuePassesValidation() {
        // SN 未注册（buffer offer 返回 false）→ 404「设备未注册」，
        // 证明校验已放行（否则报 400 而非 404）
        when(telemetryBuffer.offer(any())).thenReturn(false);
        TelemetryService service = service();
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.report(frame("SN-1", "powerKw", "1".repeat(14))));
        assertEquals(404, ex.getCode());
        verify(telemetryBuffer).offer(any());
        assertEquals(Set.of(), service.recentlyExternallyReported(List.of("SN-1")));
    }

    @Test
    void onlyAcceptedExternalTelemetryMakesSimulatorYield() {
        when(telemetryBuffer.offer(any())).thenReturn(true);
        TelemetryService service = service();
        service.reportFromSimulator(frame("SIM", "chargingPower", "1"));
        service.report(frame("REAL", "chargingPower", "1"));

        assertEquals(Set.of("REAL"), service.recentlyExternallyReported(List.of("SIM", "REAL")));
    }
}
