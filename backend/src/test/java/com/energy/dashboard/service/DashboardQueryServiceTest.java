package com.energy.dashboard.service;

import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import com.energy.tariff.service.TariffQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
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
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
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

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    private DashboardQueryService service;

    @BeforeEach
    void setUp() {
        DashboardTelemetrySupport support = new DashboardTelemetrySupport(
                jdbcTemplate, deviceInstanceMapper, productTemplateMapper, stringRedisTemplate);
        OverviewDashboardQueryService overview = new OverviewDashboardQueryService(
                jdbcTemplate, support, stringRedisTemplate);
        EvcsDashboardQueryService evcs = new EvcsDashboardQueryService(
                jdbcTemplate, support, tariffTouPeriodMapper, tariffQueryService);
        service = new DashboardQueryService(support, overview, evcs);
    }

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
        // 水位停在 48h 前 → 窗口回退到过去（stale=true），避开刷新盲区直查路径。
        // 水位查询限可见设备 SN（租户隔离）：sql 携带 sn 参数，桩须匹配 varargs 签名
        when(jdbcTemplate.queryForObject(anyString(), eq(LocalDateTime.class), any(Object[].class)))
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
    @DisplayName("充电曲线水位锚定充电桩 chargingPower：只有桩没有电表的租户，桩停报也应 stale=true")
    @SuppressWarnings("unchecked")
    void should_anchorEvcsWindowOnChargers_when_tenantHasNoMeters() {
        // 纯单测无 Spring/MP 上下文：手动初始化实体元信息，LambdaQueryWrapper 才能解析列并回填参数
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                ProductTemplate.class);
        ProductTemplate chargerTemplate = new ProductTemplate();
        chargerTemplate.setId(100L);
        // 仅 category=charger 的查询返回产品，meter 查询为空 = 该租户没有电表
        // （getSqlSegment 触发 LambdaQueryWrapper 回填参数，之后才能读到 category 值）
        when(productTemplateMapper.selectList(any())).thenAnswer(inv -> {
            var w = (com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<ProductTemplate>)
                    inv.getArgument(0);
            w.getSqlSegment();
            return w.getParamNameValuePairs().containsValue("charger") ? List.of(chargerTemplate) : List.of();
        });
        DeviceInstance charger = new DeviceInstance();
        charger.setId(1L);
        charger.setSn("CHG-1");
        charger.setProductId(100L);
        charger.setSiteId(1L);
        when(deviceInstanceMapper.selectList(any())).thenReturn(List.of(charger));
        // 水位查询：仅当锚点指标为 chargingPower 时返回 48h 前
        when(jdbcTemplate.queryForObject(anyString(), eq(LocalDateTime.class), any(Object[].class)))
                .thenAnswer(inv -> {
                    Object[] args = inv.getArguments();
                    return "chargingPower".equals(args[args.length - 1])
                            ? LocalDateTime.now().minusHours(48) : null;
                });

        Map<String, Object> result = service.evcsRevenue("day");

        assertTrue((Boolean) result.get("stale"), "桩停报 48h 应带 stale 标记，而不是默认窗口 + 空图");
    }

    @Test
    @DisplayName("充电桩列表：新鲜读数给 charging/idle，读数过旧 offline 且功率 null")
    void should_markChargerOffline_when_readingStale() {
        stubDevices();
        // chargerList 现发两条查询：chargingPower 最新读数 + chargeKwh 当日最大值（今日电量）。
        // 按 SQL 分发：chargingPower 返回 SN-1 新鲜（5kW）/ SN-2 过旧（3h 前）；chargeKwh 无数据（todayKwh=null 分支）
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String sql = (String) inv.getArguments()[0];
            if (sql.contains("chargeKwh")) {
                return List.of();
            }
            return List.of(
                    Map.of("device_sn", "SN-1", "value", 5.0,
                            "time", Timestamp.valueOf(LocalDateTime.now().minusMinutes(5))),
                    Map.of("device_sn", "SN-2", "value", 7.0,
                            "time", Timestamp.valueOf(LocalDateTime.now().minusHours(3))));
        });

        List<Map<String, Object>> list = service.chargerList();

        // devicesByCategory 返回顺序稳定（SN-1, SN-2），按序断言
        assertEquals("charging", list.get(0).get("status"));
        assertEquals(5.0, ((Number) list.get(0).get("powerKw")).doubleValue());
        assertEquals("offline", list.get(1).get("status"));
        assertNull(list.get(1).get("powerKw"), "读数过旧不应静默当作 0 功率");
    }

    @Test
    @DisplayName("充电桩列表：当日充电量与最后上报分钟数随遥测返回（新增字段正例）")
    void should_exposeTodayKwh_andLastReportMinAgo() {
        stubDevices();
        when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String sql = (String) inv.getArguments()[0];
            if (sql.contains("chargeKwh")) {
                // 当日累计充电量：SN-1 最大 7.5、SN-2 无数据
                return List.of(Map.of("device_sn", "SN-1", "v", 7.5));
            }
            // chargingPower 最新读数：SN-1 新鲜（3 分钟前）
            return List.of(Map.of(
                    "device_sn", "SN-1", "value", 5.0,
                    "time", Timestamp.valueOf(LocalDateTime.now().minusMinutes(3))));
        });

        List<Map<String, Object>> list = service.chargerList();

        assertEquals(7.5, ((Number) list.get(0).get("todayKwh")).doubleValue(),
                "当日 chargeKwh 最大值应作为该桩今日电量返回");
        assertNull(list.get(1).get("todayKwh"), "无当日数据的桩 todayKwh 应为 null");
        Object minAgo = list.get(0).get("lastReportMinAgo");
        assertTrue(minAgo instanceof Number && ((Number) minAgo).longValue() <= 3,
                "最后上报分钟数应为 0~3 分钟内");
        assertNull(list.get(1).get("lastReportMinAgo"), "SN-2 无 chargingPower 读数应为 null（从未上报）");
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

    @Test
    @DisplayName("DELTA 表码日增量：当日最大−最小；缺任一小时该日 null")
    void deltaTableReading() {
        stubDevices();
        com.energy.common.context.TenantContext.setTenantId(1L);
        com.energy.common.context.TenantContext.setVisibleSiteIds(null);
        try {
            // 11-03：每小时表码 100+h（单调递增）→ 日增量 = 123 - 100 = 23
            List<Map<String, Object>> rows = new java.util.ArrayList<>();
            for (int h = 0; h < 24; h++) {
                rows.add(Map.of(
                        "bucket", Timestamp.valueOf(LocalDateTime.parse("2026-11-03T00:00:00").plusHours(h)),
                        "v", new java.math.BigDecimal(100 + h)));
            }
            when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(rows);

            var delta = service.dailySiteSeries("importKwh", 1L,
                    LocalDateTime.parse("2026-11-03T00:00:00"), LocalDateTime.parse("2026-11-04T00:00:00"), "DELTA");
            assertEquals(0, new java.math.BigDecimal("23").compareTo(delta.get(java.time.LocalDate.of(2026, 11, 3))));
        } finally {
            com.energy.common.context.TenantContext.clear();
        }
    }

    @Test
    @DisplayName("完整自然日序列（报表行口径）：24 小时齐全才产出（SUM 求和/AVG 均值），缺任一小时该日 null")
    void completeDaySeries() {
        stubDevices();
        com.energy.common.context.TenantContext.setTenantId(1L);
        com.energy.common.context.TenantContext.setVisibleSiteIds(null);
        try {
            // 11-03 缺 05 点 → SUM 该日 null；11-04 全 24 小时 10/20 交替 → SUM 360、AVG 15
            List<Map<String, Object>> rows = new java.util.ArrayList<>();
            for (int h = 0; h < 24; h++) {
                rows.add(Map.of(
                        "bucket", Timestamp.valueOf(LocalDateTime.parse("2026-11-04T00:00:00").plusHours(h)),
                        "v", h % 2 == 0 ? new java.math.BigDecimal("10") : new java.math.BigDecimal("20")));
                if (h != 5) {
                    rows.add(Map.of(
                            "bucket", Timestamp.valueOf(LocalDateTime.parse("2026-11-03T00:00:00").plusHours(h)),
                            "v", new java.math.BigDecimal("10")));
                }
            }
            when(jdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(rows);

            // 窗口含两天（end 不含）；全在过去不触发盲区直查
            var sum = service.dailySiteSeries("importKwh", 1L,
                    LocalDateTime.parse("2026-11-03T08:00:00"), LocalDateTime.parse("2026-11-05T00:00:00"), "SUM");
            assertNull(sum.get(java.time.LocalDate.of(2026, 11, 3)), "缺 05 点的日不输出部分和");
            assertEquals(0, new java.math.BigDecimal("360").compareTo(sum.get(java.time.LocalDate.of(2026, 11, 4))));

            var avg = service.dailySiteSeries("activePower", 1L,
                    LocalDateTime.parse("2026-11-04T00:00:00"), LocalDateTime.parse("2026-11-05T00:00:00"), "AVG");
            assertEquals(0, new java.math.BigDecimal("15.0000").compareTo(avg.get(java.time.LocalDate.of(2026, 11, 4))),
                    "AVG 回归：修复前该分支恒为 null");
        } finally {
            com.energy.common.context.TenantContext.clear();
        }
    }
}
