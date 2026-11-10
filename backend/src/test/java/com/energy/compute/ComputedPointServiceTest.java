package com.energy.compute;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.compute.mapper.ComputedPointMapper;
import com.energy.dashboard.service.DashboardQueryService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 虚拟点位服务求值逻辑：站点序列取数 → 公式求值 → 缺数/除零传播 → 日折叠。
 * 期望值均为手算。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ComputedPointServiceTest {

    private static final Long SITE = 7L;

    @Mock
    private ComputedPointMapper mapper;

    @Mock
    private DashboardQueryService dashboardQuery;

    private ComputedPointService service;

    @BeforeAll
    static void initMpTableInfo() {
        // 纯 Mockito 环境无 MyBatis 装配：LambdaQueryWrapper 需要实体的 TableInfo 缓存
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                ComputedPoint.class);
    }

    @BeforeEach
    void setUp() {
        service = new ComputedPointService(mapper, dashboardQuery);
        TenantContext.setTenantId(1L);
        TenantContext.setVisibleSiteIds(null);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private static TreeMap<LocalDateTime, BigDecimal> series(String... timeValue) {
        TreeMap<LocalDateTime, BigDecimal> t = new TreeMap<>();
        for (int i = 0; i + 1 < timeValue.length; i += 2) {
            t.put(LocalDateTime.parse(timeValue[i]), new BigDecimal(timeValue[i + 1]));
        }
        return t;
    }

    private ComputedPoint point(String expression, String period, String aggregation) {
        ComputedPoint p = new ComputedPoint();
        p.setId(1L);
        p.setTenantId(1L);
        p.setSiteId(SITE);
        p.setCode("D");
        p.setName("全站总有功");
        p.setExpression(expression);
        p.setPeriod(period);
        p.setAggregation(aggregation);
        p.setEnabled(1);
        return p;
    }

    private void givenPoint(ComputedPoint p) {
        lenient().when(mapper.selectOne(any())).thenReturn(p);
        lenient().when(mapper.selectById(1L)).thenReturn(p);
    }

    @Test
    @DisplayName("hour+SUM：D=a+b 逐桶求和；引用缺数桶为 null（不补 0）")
    void hourlySumWithMissingPropagation() {
        givenPoint(point("{a}+{b}", "hour", "SUM"));
        when(dashboardQuery.hourlySiteSeries(eq("a"), eq(SITE), any(), any(), eq("SUM")))
                .thenReturn(series("2026-11-04T10:00:00", "4", "2026-11-04T11:00:00", "6"));
        when(dashboardQuery.hourlySiteSeries(eq("b"), eq(SITE), any(), any(), eq("SUM")))
                .thenReturn(series("2026-11-04T10:00:00", "1", "2026-11-04T11:00:00", "2",
                        "2026-11-04T12:00:00", "3"));

        List<Map<String, Object>> values = service.values(SITE, "D",
                LocalDateTime.parse("2026-11-04T00:00:00"), LocalDateTime.parse("2026-11-05T00:00:00"));

        assertEquals(3, values.size());
        assertEquals(0, new BigDecimal("5.00").compareTo((BigDecimal) values.get(0).get("value")));
        assertEquals(0, new BigDecimal("8.00").compareTo((BigDecimal) values.get(1).get("value")));
        assertNull(values.get(2).get("value"), "11 点 b 缺数（12 点 a 缺数）：任一引用缺数即 null");
    }

    @Test
    @DisplayName("除零：该桶为 null，不中断整条曲线")
    void divZeroIsNull() {
        givenPoint(point("{a}/{b}", "hour", "AVG"));
        when(dashboardQuery.hourlySiteSeries(any(), eq(SITE), any(), any(), eq("AVG")))
                .thenReturn(series("2026-11-04T10:00:00", "10"));
        // a、b 同名引用时取同一序列；构造除零用两个引用
        givenPoint(point("{a}/{b}", "hour", "AVG"));
        when(dashboardQuery.hourlySiteSeries(eq("a"), eq(SITE), any(), any(), eq("AVG")))
                .thenReturn(series("2026-11-04T10:00:00", "10"));
        when(dashboardQuery.hourlySiteSeries(eq("b"), eq(SITE), any(), any(), eq("AVG")))
                .thenReturn(series("2026-11-04T10:00:00", "0"));

        List<Map<String, Object>> values = service.values(SITE, "D",
                LocalDateTime.parse("2026-11-04T00:00:00"), LocalDateTime.parse("2026-11-05T00:00:00"));
        assertNull(values.get(0).get("value"));
    }

    @Test
    @DisplayName("day 粒度：窗口对齐完整自然日、24 小时齐全才求和；缺任一小时该日 null")
    void dayFoldSum() {
        givenPoint(point("{a}+{b}", "day", "SUM"));
        // 11-03 全 24 小时齐全：每小时 1+1=2 → 日 48；11-04 a 全 24 小时但 b 缺 05 点 → 该日 null
        TreeMap<LocalDateTime, BigDecimal> a = new TreeMap<>();
        TreeMap<LocalDateTime, BigDecimal> b = new TreeMap<>();
        for (int h = 0; h < 24; h++) {
            a.put(LocalDateTime.parse("2026-11-03T00:00:00").plusHours(h), BigDecimal.ONE);
            a.put(LocalDateTime.parse("2026-11-04T00:00:00").plusHours(h), new BigDecimal("2"));
            b.put(LocalDateTime.parse("2026-11-03T00:00:00").plusHours(h), BigDecimal.ONE);
            if (h != 5) {
                b.put(LocalDateTime.parse("2026-11-04T00:00:00").plusHours(h), BigDecimal.ONE);
            }
        }
        when(dashboardQuery.hourlySiteSeries(eq("a"), eq(SITE), any(), any(), eq("SUM"))).thenReturn(a);
        when(dashboardQuery.hourlySiteSeries(eq("b"), eq(SITE), any(), any(), eq("SUM"))).thenReturn(b);

        List<Map<String, Object>> values = service.values(SITE, "D",
                LocalDateTime.parse("2026-11-03T08:00:00"), LocalDateTime.parse("2026-11-05T00:00:00"));

        // 窗口 [11-03 08:00, 11-05 00:00) 对齐到 [11-03, 11-05) → 两个完整日
        assertEquals(2, values.size());
        assertEquals(0, new BigDecimal("48.00").compareTo((BigDecimal) values.get(0).get("value")),
                "11-03 24 小时齐全：Σ(a+b) = 48");
        assertNull(values.get(1).get("value"), "11-04 05 点 b 缺数 → 该日 null（不输出部分和）");
    }

    @Test
    @DisplayName("day 粒度窗口不足一个完整自然日：返回空列表而非部分日")
    void dayWindowTooShort() {
        givenPoint(point("{a}", "day", "SUM"));
        when(dashboardQuery.hourlySiteSeries(eq("a"), eq(SITE), any(), any(), eq("SUM")))
                .thenReturn(series("2026-11-04T10:00:00", "5"));

        List<Map<String, Object>> values = service.values(SITE, "D",
                LocalDateTime.parse("2026-11-04T10:00:00"), LocalDateTime.parse("2026-11-04T18:00:00"));
        assertTrue(values.isEmpty(), "同日内的窗口不产出任何「日值」");
    }

    @Test
    @DisplayName("day+AVG 创建被拒（日均值需样本加权，未实现即明确拒绝）")
    void dayAvgRejected() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.create(point("{a}", "day", "AVG")));
        assertTrue(e.getMessage().contains("day 粒度仅支持 SUM"));
    }

    @Test
    @DisplayName("表达式保存时预解析：注入串/语法错误转 400 业务错误，不落库")
    void expressionValidatedOnSave() {
        ComputedPoint bad = point("T(java.lang.Runtime)", "hour", "SUM");
        BusinessException e = assertThrows(BusinessException.class, () -> service.create(bad));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("公式语法错误"));

        ComputedPoint syntax = point("{a}+", "hour", "SUM");
        assertThrows(BusinessException.class, () -> service.create(syntax));
    }

    @Test
    @DisplayName("未知/停用点位取数 404")
    void unknownPoint404() {
        when(mapper.selectOne(any())).thenReturn(null);
        BusinessException e = assertThrows(BusinessException.class, () -> service.values(SITE, "X",
                LocalDateTime.parse("2026-11-04T00:00:00"), LocalDateTime.parse("2026-11-05T00:00:00")));
        assertEquals(404, e.getCode());
    }

    @Test
    @DisplayName("跨租户点位更新/删除按 404（不泄露存在性）")
    void crossTenant404() {
        ComputedPoint other = point("{a}", "hour", "SUM");
        other.setTenantId(2L);
        when(mapper.selectById(1L)).thenReturn(other);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.update(1L, point("{a}", "hour", "SUM")));
        assertEquals(404, e.getCode());
        assertThrows(BusinessException.class, () -> service.delete(1L));
    }

    @Test
    @DisplayName("AVG 聚合向取数层传 sum=false（站点平均功率语义）")
    void avgPassesSumFalse() {
        givenPoint(point("{a}", "hour", "AVG"));
        when(dashboardQuery.hourlySiteSeries(eq("a"), eq(SITE), any(), any(), eq("AVG")))
                .thenReturn(series("2026-11-04T10:00:00", "3.6"));

        List<Map<String, Object>> values = service.values(SITE, "D",
                LocalDateTime.parse("2026-11-04T00:00:00"), LocalDateTime.parse("2026-11-05T00:00:00"));
        assertEquals(0, new BigDecimal("3.60").compareTo((BigDecimal) values.get(0).get("value")));
    }
}
