package com.energy.dashboard.service;

import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import com.energy.tariff.service.TariffQueryService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * {@link DashboardQueryService} 小时曲线多设备合计与读数新鲜度单元测试。
 *
 * <p>JdbcTemplate 按 SQL 特征打桩：hourly_telemetry_agg 聚合层 / device_telemetry
 * 原表 / DISTINCT ON 最新读数分别返回构造行，验证 Java 侧合并口径。</p>
 */
@ExtendWith(MockitoExtension.class)
class DashboardQueryServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private DeviceInstanceMapper deviceInstanceMapper;

    @Mock
    private ProductTemplateMapper productTemplateMapper;

    @Mock
    private TariffTouPeriodMapper tariffTouPeriodMapper;

    @Mock
    private TariffQueryService tariffQueryService;

    @InjectMocks
    private DashboardQueryService service;

    private void stubDevices() {
        ProductTemplate template = new ProductTemplate();
        template.setId(100L);
        when(productTemplateMapper.selectList(any())).thenReturn(List.of(template));

        DeviceInstance d1 = new DeviceInstance();
        d1.setId(1L);
        d1.setSn("SN-1");
        d1.setProductId(100L);
        d1.setSiteId(1L);
        d1.setName("设备1");
        DeviceInstance d2 = new DeviceInstance();
        d2.setId(2L);
        d2.setSn("SN-2");
        d2.setProductId(100L);
        d2.setSiteId(1L);
        d2.setName("设备2");
        when(deviceInstanceMapper.selectList(any())).thenReturn(List.of(d1, d2));
    }

    @Test
    @DisplayName("小时曲线：多设备同桶累加（10+5=15），不再后写覆盖（旧口径得 5）")
    void should_sumDevicesInSameHourBucket() {
        stubDevices();
        // 水位停在 48h 前 → 窗口回退到过去（stale=true），避开刷新盲区直查路径
        when(jdbcTemplate.queryForObject(anyString(), eq(LocalDateTime.class)))
                .thenReturn(LocalDateTime.now().minusHours(48));
        // 聚合层：activePower 桶 0 两台设备各一行（10 / 5），其余指标无数据
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> {
            // varargs 被 Mockito 平铺：args = [sql, 参数...]
            Object[] args = inv.getArguments();
            String sql = (String) args[0];
            Object[] p = java.util.Arrays.copyOfRange(args, 1, args.length);
            if (sql.contains("hourly_telemetry_agg") && "activePower".equals(p[p.length - 3])) {
                return List.of(Map.of("b", 0, "v", 10.0), Map.of("b", 0, "v", 5.0));
            }
            return List.of();
        });

        Map<String, Object> result = service.powerCurve();

        assertEquals(15.0, ((Number) ((List<?>) result.get("load")).get(0)).doubleValue(),
                "同桶多设备应合计为 15 而非后写覆盖的 5");
        assertTrue((Boolean) result.get("stale"), "窗口回退历史水位应带 stale 标记");
        assertEquals(0.0, ((Number) ((List<?>) result.get("pv")).get(0)).doubleValue());
    }

    @Test
    @DisplayName("充电桩列表：新鲜读数给 charging/idle，读数过旧 offline 且功率 null")
    void should_markChargerOffline_when_readingStale() {
        stubDevices();
        // 每桩最新一条 chargingPower：SN-1 新鲜（5kW）、SN-2 过旧（3h 前）
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> List.of(
                Map.of("device_sn", "SN-1", "value", 5.0,
                        "time", Timestamp.valueOf(LocalDateTime.now().minusMinutes(5))),
                Map.of("device_sn", "SN-2", "value", 7.0,
                        "time", Timestamp.valueOf(LocalDateTime.now().minusHours(3)))));

        List<Map<String, Object>> list = service.chargerList();

        // devicesByCategory 返回顺序稳定（SN-1, SN-2），按序断言
        assertEquals("charging", list.get(0).get("status"));
        assertEquals(5.0, ((Number) list.get(0).get("powerKw")).doubleValue());
        assertEquals("offline", list.get(1).get("status"));
        assertNull(list.get(1).get("powerKw"), "读数过旧不应静默当作 0 功率");
    }

    @Test
    @DisplayName("SOC：仅新鲜读数参与均值；全部过旧返回 null（不静默 0）")
    void should_returnNullSoc_when_allReadingsStale() {
        stubDevices();
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> List.of(
                Map.of("device_sn", "SN-1", "value", 80.0,
                        "time", Timestamp.valueOf(LocalDateTime.now().minusMinutes(5))),
                Map.of("device_sn", "SN-2", "value", 20.0,
                        "time", Timestamp.valueOf(LocalDateTime.now().minusHours(3)))));

        Double soc = service.latestSoc(null);

        assertEquals(80.0, soc, "只有 SN-1 的 80% 是新鲜读数，SN-2 过旧不计入均值");
    }

    @Test
    @DisplayName("SOC：无任何新鲜读数返回 null")
    void should_returnNull_when_noFreshSocReading() {
        stubDevices();
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> List.of(
                Map.of("device_sn", "SN-1", "value", 80.0,
                        "time", Timestamp.valueOf(LocalDateTime.now().minusHours(3)))));

        assertNull(service.latestSoc(null));
    }
}
