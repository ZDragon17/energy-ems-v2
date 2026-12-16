package com.energy.device.service;

import com.energy.common.exception.BusinessException;
import com.energy.device.dto.DeviceTelemetryHistory;
import com.energy.device.entity.DeviceInstance;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link DeviceTelemetryQueryService} 单元测试：窗口/分桶参数收敛、按指标分组、越权设备不查库。
 */
@ExtendWith(MockitoExtension.class)
class DeviceTelemetryQueryServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private DeviceInstanceService deviceInstanceService;

    @InjectMocks
    private DeviceTelemetryQueryService service;

    @Test
    @DisplayName("窗口/分桶越界被收敛到上下限，结果按指标分组且保持时间顺序")
    void should_clampWindowAndGroupByMetric() {
        DeviceInstance device = new DeviceInstance();
        device.setSn("SN-9");
        when(deviceInstanceService.getById(9L)).thenReturn(device);
        when(jdbcTemplate.query(anyString(), any(PreparedStatementSetter.class), any(RowMapper.class)))
                .thenReturn(List.of(
                        row("activePower", "2026-12-04 10:00", "3.5"),
                        row("soc", "2026-12-04 09:00", "50"),
                        row("soc", "2026-12-04 10:00", "52")));

        DeviceTelemetryHistory out = service.query(9L, 1000, 1);

        assertEquals(DeviceTelemetryQueryService.MAX_HOURS, 72);
        assertEquals(60, out.bucketSeconds(), "过小的分桶收敛到 60 秒");
        assertEquals("SN-9", out.sn());
        assertEquals(9L, out.deviceId());
        assertEquals(2, out.series().size());
        assertEquals("activePower", out.series().get(0).metric());
        assertEquals("soc", out.series().get(1).metric());
        assertEquals(List.of("2026-12-04 09:00", "2026-12-04 10:00"),
                out.series().get(1).points().stream().map(DeviceTelemetryHistory.Point::time).toList());
        assertEquals(new BigDecimal("52"), out.series().get(1).points().get(1).avg());
        assertEquals(12L, out.series().get(1).points().get(1).count());
    }

    @Test
    @DisplayName("分桶宽度随窗口自适应：≤3h 用 5 分钟，24h 用 1 小时，72h 用 3 小时")
    void should_pickDefaultBucketFromWindow() {
        assertEquals(300, DeviceTelemetryQueryService.defaultBucket(2));
        assertEquals(3600, DeviceTelemetryQueryService.defaultBucket(24));
        assertEquals(3 * 3600, DeviceTelemetryQueryService.defaultBucket(72));
    }

    @Test
    @DisplayName("设备不可见/不存在 → 沿用 getById 的异常，不触达遥测表")
    void should_notQueryTelemetry_whenDeviceInvisible() {
        when(deviceInstanceService.getById(9L)).thenThrow(new BusinessException(403, "设备不属于当前租户"));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.query(9L, null, null));

        assertEquals(403, ex.getCode());
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    @DisplayName("窗口内无数据 → series 为空列表而非 null")
    void should_returnEmptySeries_whenNoTelemetry() {
        DeviceInstance device = new DeviceInstance();
        device.setId(9L);
        device.setSn("SN-9");
        when(deviceInstanceService.getById(9L)).thenReturn(device);
        when(jdbcTemplate.query(anyString(), any(PreparedStatementSetter.class), any(RowMapper.class)))
                .thenReturn(List.of());

        DeviceTelemetryHistory out = service.query(9L, 24, null);

        assertEquals(3600, out.bucketSeconds());
        assertTrue(out.series().isEmpty());
    }

    private static Map<String, Object> row(String metric, String time, String avg) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("metric", metric);
        row.put("time", time);
        row.put("avg", new BigDecimal(avg));
        row.put("min", new BigDecimal(avg));
        row.put("max", new BigDecimal(avg));
        row.put("cnt", 12L);
        return row;
    }
}
