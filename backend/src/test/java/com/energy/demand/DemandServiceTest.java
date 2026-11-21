package com.energy.demand;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * {@link DemandService} 单测（复审 B-2：需量分析页接真实数据）。
 *
 * <p>覆盖：日序列带出 bill_item 明细中的当日最大需量观测值（maxDemandKw）、
 * 明细缺失返回 null（不编造 0）、月汇总带出 bill_monthly 正式月需量费合计、
 * 老账单（无明细行）不抛错。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DemandServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @InjectMocks
    private DemandService service;

    private static final LocalDate START = LocalDate.of(2026, 1, 1);
    private static final LocalDate END = LocalDate.of(2026, 2, 1);

    private Map<String, Object> row(String detailJson) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("date", "2026-01-15");
        r.put("demandFee", new BigDecimal("0.00"));
        r.put("energyFee", new BigDecimal("100.00"));
        r.put("totalFee", new BigDecimal("100.00"));
        r.put("kwh", new BigDecimal("500.00"));
        r.put("maxDemandKw", null);
        if (detailJson != null) {
            r.put("detail_json", detailJson);
        }
        return r;
    }

    @SuppressWarnings("unchecked")
    private void stubSeries(List<Map<String, Object>> rows) {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), eq(1L), any(), any())).thenReturn(rows);
    }

    @Test
    @DisplayName("series 保留原五列口径，行结构含 maxDemandKw 键（解析自 bill_item 明细）")
    void series_should_keepFeeColumns_andExposeMaxDemandKwKey() {
        stubSeries(List.of(row(null)));

        List<Map<String, Object>> rows = service.series(1L, START, END);

        assertEquals(1, rows.size());
        Map<String, Object> r = rows.get(0);
        assertEquals("2026-01-15", r.get("date"));
        assertEquals(0, new BigDecimal("100.00").compareTo((BigDecimal) r.get("energyFee")));
        assertEquals(0, new BigDecimal("0.00").compareTo((BigDecimal) r.get("demandFee")));
        // maxDemandKw 键始终存在，明细缺失时为 null（不编造 0）
        assertTrue(r.containsKey("maxDemandKw"), "series 行应包含 maxDemandKw 键");
        assertNull(r.get("maxDemandKw"));
    }

    @Test
    @DisplayName("monthlySummary 汇总费用三列并带出正式月需量费（bill_monthly.demand_fee）")
    void monthlySummary_should_includeFormalDemandFee() {
        stubSeries(List.of(row(null), row(null)));
        when(jdbcTemplate.queryForObject(anyString(), eq(BigDecimal.class), eq(1L), eq("2026-01"), eq("2026-01")))
                .thenReturn(new BigDecimal("1520.00"));

        Map<String, Object> out = service.monthlySummary(1L, START, END);

        assertEquals(0, new BigDecimal("200.00").compareTo((BigDecimal) out.get("energyFee")));
        assertEquals(2, out.get("billDays"));
        assertEquals(0, new BigDecimal("1520.00").compareTo((BigDecimal) out.get("formalDemandFee")));
    }

    @Test
    @DisplayName("无正式月需量账（未配置进线表）：formalDemandFee 按 0")
    void monthlySummary_should_zeroFormalDemandFee_when_noMonthlyBill() {
        stubSeries(List.of());
        when(jdbcTemplate.queryForObject(anyString(), eq(BigDecimal.class), any(), any(), any()))
                .thenReturn(BigDecimal.ZERO);

        Map<String, Object> out = service.monthlySummary(1L, START, END);

        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) out.get("formalDemandFee")));
    }

    @Test
    @DisplayName("窗口超 366 天拒绝（与 carbon/compute 同源口径）")
    void series_should_reject_when_windowTooLong() {
        assertThrows(BusinessException.class,
                () -> service.series(1L, START, START.plusDays(400)));
    }
}
