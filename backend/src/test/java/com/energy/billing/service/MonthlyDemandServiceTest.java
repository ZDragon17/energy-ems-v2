package com.energy.billing.service;

import com.energy.billing.config.BillingDemandProperties;
import com.energy.billing.engine.TariffSnapshotService;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.service.TariffQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MonthlyDemandServiceTest {
    private static final long SITE_ID = 7L;
    private static final YearMonth MONTH = YearMonth.of(2026, 2);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final TariffSnapshotService snapshots = mock(TariffSnapshotService.class);
    private final TariffQueryService tariffs = mock(TariffQueryService.class);
    private final BillingDemandProperties properties = new BillingDemandProperties();
    private final BillingMeterScope scope = mock(BillingMeterScope.class);
    private final MonthlyDemandService service = new MonthlyDemandService(db, snapshots, tariffs, properties, scope);

    @BeforeEach
    void configureMeter() {
        properties.getMetersBySite().put("7", List.of("main"));
        when(scope.resolve(SITE_ID)).thenReturn(new BillingMeterScope.Scope(List.of("main"), true, "[\"main\"]"));
        TariffScheme scheme = new TariffScheme();
        scheme.setId(10L);
        when(tariffs.findEffectiveScheme(eq(SITE_ID), any())).thenReturn(scheme);
    }

    @Test
    void usesMonthlyMaximumOfFixedQuarterHourAveragesAndExplicitTariff() {
        setPrice("38");
        List<DemandWindowIntegrator.PowerSample> readings = new ArrayList<>();
        LocalDateTime start = MONTH.atDay(1).atStartOfDay();
        LocalDateTime end = start.plusMonths(1);
        for (LocalDateTime time = start; !time.isAfter(end); time = time.plusMinutes(5)) {
            // 短峰值 70 kW 横跨 5 分钟，所在 15 分钟窗口平均为 30 kW。
            readings.add(new DemandWindowIntegrator.PowerSample(time,
                    BigDecimal.valueOf(time.equals(start.plusMinutes(5)) ? 70 : 10)));
        }
        setPowerReadings(readings);

        var demand = service.formalMonthlyDemand(SITE_ID, MONTH);
        assertEquals(new BigDecimal("30.000000"), demand.maxDemandKw());
        assertEquals(new BigDecimal("38"), demand.pricePerKw());
    }

    @Test
    void rejectsMissingExplicitPrice() {
        when(db.query(contains("FROM tariff_demand"), any(RowMapper.class), eq(10L))).thenReturn(List.of());
        var error = assertThrows(BusinessException.class, () -> service.formalMonthlyDemand(SITE_ID, MONTH));
        assertEquals(422, error.getCode());
        assertTrue(error.getMessage().contains("无明确需量价"));
    }

    @Test
    void rejectsMissingPowerReadings() {
        setPrice("38");
        setPowerReadings(List.of());
        var error = assertThrows(BusinessException.class, () -> service.formalMonthlyDemand(SITE_ID, MONTH));
        assertEquals(422, error.getCode());
        assertTrue(error.getMessage().contains("数据不完整"));
    }

    @SuppressWarnings("unchecked")
    private void setPrice(String price) {
        when(db.query(contains("FROM tariff_demand"), any(RowMapper.class), eq(10L)))
                .thenReturn(List.of(new BigDecimal(price)));
    }

    @SuppressWarnings("unchecked")
    private void setPowerReadings(List<DemandWindowIntegrator.PowerSample> samples) {
        when(db.query(contains("FROM device_telemetry"), any(RowMapper.class), eq("main"),
                any(Timestamp.class), any(Timestamp.class))).thenReturn(samples);
    }
}
