package com.energy.carbon;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.dashboard.service.DashboardQueryService;
import com.energy.carbon.mapper.EmissionFactorMapper;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 能碳服务单测（口径经用户确认）：购电=账单−光伏自用（零碳）、异常负值封 0、
 * 因子缺省回退 0.5366、因子维护校验。期望值手算。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CarbonServiceTest {

    private static final Long SITE = 7L;

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private DashboardQueryService dashboardQuery;

    @Mock
    private EmissionFactorMapper factorMapper;

    private CarbonService service;

    @BeforeAll
    static void initMpTableInfo() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                EmissionFactor.class);
    }

    @BeforeEach
    void setUp() {
        service = new CarbonService(jdbcTemplate, dashboardQuery, factorMapper);
        TenantContext.setTenantId(1L);
        TenantContext.setVisibleSiteIds(null);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    /** 打桩账单行（服务层用 queryForList 取数） */
    private final List<Map<String, Object>> stubbedBill = new java.util.ArrayList<>();

    private void stubBill(LocalDate day, String kwh) {
        lenient().when(jdbcTemplate.queryForList(anyString(), eq(SITE), any(), any())).thenAnswer(inv -> stubbedBill);
        stubbedBill.add(java.util.Map.of(
                "bill_date", java.sql.Date.valueOf(day),
                "kwh", new BigDecimal(kwh)));
    }

    @Test
    @DisplayName("核心口径：购电=账单−光伏自用×0.5366；光伏>账单封 0")
    void purchaseAndFactorMath() {
        // 内置因子（无配置行）
        when(factorMapper.selectList(any())).thenReturn(List.of());
        // 11-03：账单 100，光伏 30 → 购电 70 → 70×0.5366 = 37.562 → 37.56
        stubBill(LocalDate.parse("2026-11-03"), "100");
        // 11-04：账单 50，光伏 80 → 负值封 0 → 0 排放
        stubBill(LocalDate.parse("2026-11-04"), "50");
        TreeMap<LocalDate, BigDecimal> pv = new TreeMap<>();
        pv.put(LocalDate.parse("2026-11-03"), new BigDecimal("30"));
        pv.put(LocalDate.parse("2026-11-04"), new BigDecimal("80"));
        when(dashboardQuery.dailySiteSeries(eq("dailyYield"), eq(SITE), any(), any(), eq("MAX"))).thenReturn(pv);

        Map<String, Object> out = service.monthly(SITE,
                LocalDate.parse("2026-11-03"), LocalDate.parse("2026-11-05"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> days = (List<Map<String, Object>>) out.get("days");
        assertEquals(0, new BigDecimal("70.00").compareTo((BigDecimal) days.get(0).get("purchaseKwh")));
        assertEquals(0, new BigDecimal("37.56").compareTo((BigDecimal) days.get(0).get("emissionKg")));
        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) days.get(1).get("purchaseKwh")), "负值封 0");
        assertEquals(0, new BigDecimal("0.5366").compareTo((BigDecimal) out.get("factor")), "内置因子 0.5366");
        // 合计：(70+0)×0.5366 = 37.562 → 37.56
        assertEquals(0, new BigDecimal("37.56").compareTo((BigDecimal) out.get("totalEmissionKg")));
        assertTrue(String.valueOf(out.get("note")).contains("光伏零碳"));
    }

    @Test
    @DisplayName("配置因子生效：取最新年份启用行")
    void configuredFactorWins() {
        EmissionFactor f2021 = new EmissionFactor();
        f2021.setYear(2021);
        f2021.setFactor(new BigDecimal("0.5568"));
        f2021.setSource("2021 公告");
        when(factorMapper.selectList(any())).thenReturn(List.of(f2021));
        stubBill(LocalDate.parse("2026-11-03"), "100");

        Map<String, Object> out = service.monthly(SITE,
                LocalDate.parse("2026-11-03"), LocalDate.parse("2026-11-04"));
        assertEquals(0, new BigDecimal("0.5568").compareTo((BigDecimal) out.get("factor")));
        // 100 × 0.5568 = 55.68
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> days = (List<Map<String, Object>>) out.get("days");
        assertEquals(0, new BigDecimal("55.68").compareTo((BigDecimal) days.get(0).get("emissionKg")));
    }

    @Test
    @DisplayName("因子维护校验：年份越界/因子越界拒绝；重复键 409")
    void factorValidation() {
        EmissionFactor bad = new EmissionFactor();
        bad.setYear(2200);
        bad.setFactor(BigDecimal.ONE);
        assertThrows(BusinessException.class, () -> service.createFactor(bad));

        EmissionFactor huge = new EmissionFactor();
        huge.setYear(2023);
        huge.setFactor(new BigDecimal("50"));
        assertThrows(BusinessException.class, () -> service.createFactor(huge));

        EmissionFactor ok = new EmissionFactor();
        ok.setYear(2023);
        ok.setFactor(new BigDecimal("0.5366"));
        when(factorMapper.insert(any(EmissionFactor.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("dup"));
        assertEquals(409, assertThrows(BusinessException.class, () -> service.createFactor(ok)).getCode());
    }
}
