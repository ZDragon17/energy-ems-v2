package com.energy.report;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.dashboard.service.DashboardQueryService;
import com.energy.report.mapper.ReportTemplateMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 自定义报表服务单测：列=完整自然日、缺数 null 不补 0、聚合口径、行校验。
 * 期望值手算。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReportServiceTest {

    private static final Long SITE = 7L;

    @Mock
    private ReportTemplateMapper mapper;

    @Mock
    private DashboardQueryService dashboardQuery;

    private ReportService service;

    @BeforeAll
    static void initMpTableInfo() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                ReportTemplate.class);
    }

    @BeforeEach
    void setUp() {
        com.energy.site.mapper.SiteMapper siteMapper = org.mockito.Mockito.mock(com.energy.site.mapper.SiteMapper.class);
        org.mockito.Mockito.when(siteMapper.selectById(org.mockito.ArgumentMatchers.any())).thenReturn(new com.energy.site.entity.Site());
        service = new ReportService(mapper, siteMapper, dashboardQuery, new ObjectMapper());
        TenantContext.setTenantId(1L);
        TenantContext.setVisibleSiteIds(null);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private ReportTemplate template(String rowsJson) {
        ReportTemplate t = new ReportTemplate();
        t.setId(1L);
        t.setTenantId(1L);
        t.setSiteId(SITE);
        t.setName("日报");
        t.setGranularity("day");
        t.setRowsJson(rowsJson);
        t.setEnabled(1);
        return t;
    }

    @Test
    @DisplayName("生成：列=窗口内完整日；SUM 行按日求和、缺数日 null")
    void generateSum() {
        when(mapper.selectById(1L)).thenReturn(template(
                "[{\"ref\":\"importKwh\",\"label\":\"总用电\",\"agg\":\"SUM\"}]"));
        // dailySiteSeries 已保证完整日语义：11-03=48，11-04 缺数 null
        TreeMap<LocalDate, BigDecimal> s = new TreeMap<>();
        s.put(LocalDate.parse("2026-11-03"), new BigDecimal("48"));
        s.put(LocalDate.parse("2026-11-04"), null);
        when(dashboardQuery.dailySiteSeries(eq("importKwh"), eq(SITE), any(), any(), eq("SUM"))).thenReturn(s);

        Map<String, Object> out = service.generate(1L, SITE,
                LocalDateTime.parse("2026-11-03T08:00:00"), LocalDateTime.parse("2026-11-05T00:00:00"));

        assertEquals(List.of("2026-11-03", "2026-11-04"), out.get("columns"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("rows");
        assertEquals(1, rows.size());
        assertEquals(0, new BigDecimal("48.00").compareTo((BigDecimal) ((List<?>) rows.get(0).get("values")).get(0)));
        assertNull(((List<?>) rows.get(0).get("values")).get(1), "11-04 缺数日为 null，不补 0");
    }

    @Test
    @DisplayName("AVG 行：日内小时均值简单平均（页脚声明口径）")
    void generateAvg() {
        when(mapper.selectById(1L)).thenReturn(template(
                "[{\"ref\":\"activePower\",\"label\":\"平均功率\",\"agg\":\"AVG\"}]"));
        TreeMap<LocalDate, BigDecimal> s = new TreeMap<>();
        s.put(LocalDate.parse("2026-11-03"), new BigDecimal("15.0000"));
        when(dashboardQuery.dailySiteSeries(eq("activePower"), eq(SITE), any(), any(), eq("AVG"))).thenReturn(s);

        Map<String, Object> out = service.generate(1L, SITE,
                LocalDateTime.parse("2026-11-03T00:00:00"), LocalDateTime.parse("2026-11-04T00:00:00"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("rows");
        assertEquals(0, new BigDecimal("15.00").compareTo((BigDecimal) ((List<?>) rows.get(0).get("values")).get(0)));
        assertTrue(String.valueOf(out.get("note")).contains("简单平均"));
    }

    @Test
    @DisplayName("行校验：指标名非法/空行/未知聚合拒绝（保存时拦截）")
    void rowValidation() {
        assertThrows(BusinessException.class,
                () -> service.create(template("[{\"ref\":\"a;drop\",\"label\":\"x\"}]")));
        assertThrows(BusinessException.class, () -> service.create(template("[]")));
        assertThrows(BusinessException.class,
                () -> service.create(template("[{\"ref\":\"a\",\"label\":\"x\",\"agg\":\"MEAN\"}]")));
    }

    @Test
    @DisplayName("跨租户模板更新 404")
    void crossTenant404() {
        ReportTemplate other = template("[]");
        other.setTenantId(2L);
        when(mapper.selectById(1L)).thenReturn(other);
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.update(1L, template("[]"))).getCode());
    }
}
