package com.energy.billing.service;

import com.energy.billing.config.BillingDemandProperties;
import com.energy.billing.engine.TariffSnapshotService;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.service.TariffQueryService;
import com.energy.tariff.service.TariffSnapshotView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 月需量正式结算（F1，2026-11-06 业务确认口径）。
 *
 * <p>只在站点已由管理员显式配置「互不重叠进线表」时计算正式月需量：</p>
 * <ol>
 *   <li>进线 SN 必须属于本站、未删除且为 meter 类产品；不得自动把全部电表当进线；</li>
 *   <li>按 Asia/Shanghai 自然月固定 15 分钟窗口（00:00–00:15…），对每块进线表用线性
 *       时间积分求窗口平均功率，多进线先按窗口求和，再取整月最大；</li>
 *   <li>整月任一窗口/任一进线缺数、无明确需量价、月内价不一致 → 422 拒绝正式月单；</li>
 *   <li>需量价只取快照或 tariff_demand 明确配置，<b>不使用 38 元/kW 缺省兜底</b>。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MonthlyDemandService {

    private final JdbcTemplate jdbcTemplate;
    private final TariffSnapshotService tariffSnapshotService;
    private final TariffQueryService tariffQueryService;
    private final BillingDemandProperties demandProperties;
    private final BillingMeterScope billingMeterScope;

    /**
     * 正式月需量结果。
     *
     * @param maxDemandKw 站点进线 15 分钟平均需量月最大值（kW）
     * @param pricePerKw  该月明确需量价（元/kW·月）
     */
    public record FormalDemand(BigDecimal maxDemandKw, BigDecimal pricePerKw) {
    }

    /**
     * 计算站点某完整自然月的正式需量。
     *
     * @param siteId 站点ID
     * @param ym     账期月（须已整月过去，由调用方校验）
     * @return 正式需量；站点未配置正式进线表返回 {@code null}（不出正式需量账）
     * @throws BusinessException 422：进线配置无效 / 任一窗口缺数 / 无明确需量价 / 月内价不一致
     */
    public FormalDemand formalMonthlyDemand(Long siteId, YearMonth ym) {
        if (demandProperties.metersFor(siteId).isEmpty()) {
            log.warn("站点未配置正式月需量进线表, 月单不出正式需量账(需求量费按 0): siteId={} month={}",
                    siteId, ym);
            return null;
        }
        List<String> meters = billingMeterScope.resolve(siteId).meters();
        BigDecimal price = resolveMonthPrice(siteId, ym);
        BigDecimal maxKw = monthMaxDemand(siteId, ym, meters);
        return new FormalDemand(maxKw, price);
    }

    /**
     * 月内逐日需量价必须存在且一致。优先使用日快照，活表同方案只取一次明确需量价。
     */
    private BigDecimal resolveMonthPrice(Long siteId, YearMonth ym) {
        BigDecimal monthPrice = null;
        Map<Long, BigDecimal> schemePrices = new HashMap<>();
        for (LocalDate d = ym.atDay(1); !d.isAfter(ym.atEndOfMonth()); d = d.plusDays(1)) {
            TariffSnapshotView snapshot = tariffSnapshotService.findForDate(siteId, d);
            BigDecimal price = snapshot == null ? null : snapshot.demandPricePerKw();
            if (price == null) {
                TariffScheme scheme = tariffQueryService.findEffectiveScheme(siteId, d);
                if (scheme != null) {
                    price = schemePrices.computeIfAbsent(scheme.getId(), this::querySchemePrice);
                }
            }
            if (price == null || price.signum() <= 0) {
                throw new BusinessException(422, "站点 " + siteId + " " + d
                        + " 无明确需量价(tariff_demand max 或费率快照缺失)，拒绝出具正式月单");
            }
            if (monthPrice == null) {
                monthPrice = price;
            } else if (monthPrice.compareTo(price) != 0) {
                throw new BusinessException(422, "站点 " + siteId + " " + ym
                        + " 月内需量价不一致: " + monthPrice + " vs " + price + "（" + d + "），拒绝出具正式月单");
            }
        }
        return monthPrice;
    }

    private BigDecimal querySchemePrice(Long schemeId) {
        List<BigDecimal> rows = jdbcTemplate.query(
                "SELECT price_per_kw FROM tariff_demand WHERE scheme_id = ? AND demand_type = 'max' LIMIT 1",
                (rs, i) -> rs.getBigDecimal("price_per_kw"), schemeId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 站点整月 15 分钟窗口需量最大值：每块进线先求各窗口平均功率，再按窗口求和取月最大。
     */
    private BigDecimal monthMaxDemand(Long siteId, YearMonth ym, List<String> sns) {
        LocalDateTime monthStart = ym.atDay(1).atStartOfDay();
        LocalDateTime monthEnd = ym.atDay(1).plusMonths(1).atStartOfDay();
        Duration maxGap = Duration.ofSeconds(Math.max(1, demandProperties.getMaxSampleGapSeconds()));

        BigDecimal[] siteWindows = new BigDecimal[ym.lengthOfMonth() * 96];
        Arrays.fill(siteWindows, BigDecimal.ZERO);
        for (String sn : sns) {
            List<DemandWindowIntegrator.PowerSample> samples = jdbcTemplate.query(
                    "SELECT time, value FROM device_telemetry WHERE device_sn = ? AND metric = 'activePower' "
                            + "AND time >= ? AND time <= ? ORDER BY time",
                    (rs, i) -> new DemandWindowIntegrator.PowerSample(
                            rs.getTimestamp("time").toLocalDateTime(), rs.getBigDecimal("value")),
                    sn, Timestamp.valueOf(monthStart.minus(maxGap)), Timestamp.valueOf(monthEnd.plus(maxGap)));

            LocalDateTime ws = monthStart;
            for (int i = 0; i < siteWindows.length; i++, ws = ws.plusMinutes(15)) {
                BigDecimal avg = DemandWindowIntegrator.windowAverageKw(samples, ws, ws.plusMinutes(15), maxGap);
                if (avg == null) {
                    throw new BusinessException(422, "站点 " + siteId + " 进线 " + sn + " 的 15 分钟窗口 "
                            + ws + " 数据不完整（缺基线/封口或采样间隔超过 "
                            + demandProperties.getMaxSampleGapSeconds() + " 秒），拒绝出具正式月单");
                }
                siteWindows[i] = siteWindows[i].add(avg);
            }
        }
        return Arrays.stream(siteWindows).max(BigDecimal::compareTo).orElseThrow().setScale(6, RoundingMode.HALF_UP);
    }
}
