package com.energy.ai.service;

import com.energy.ai.model.AccuracyReport;
import com.energy.ai.model.ForecastPoint;
import com.energy.ai.model.ForecastResult;
import com.energy.site.entity.Site;
import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * AI 预测编排：取数（AiForecastQueryService）→ 算法（Load/PvForecaster、DispatchOptimizer）→ 回测。
 *
 * <p>四个公开入口均以 {@link Observed} 标注：自动产出耗时/错误指标与 OTel span
 *（Micrometer Observation 由 Spring Boot 自动配置），供 Prometheus/Grafana 观测
 * 预测链路健康度。</p>
 */
@Service
@RequiredArgsConstructor
public class AiForecastService {

    /** 历史取数窗口（天）：够覆盖同日型 4 天 + 退化口径 7 天 */
    static final int HISTORY_WINDOW_DAYS = 14;

    private final AiForecastQueryService query;
    private final LoadForecaster loadForecaster;
    private final PvForecaster pvForecaster;
    private final DispatchOptimizer dispatchOptimizer;

    @Observed(name = "energy.ai.forecast.load")
    public ForecastResult loadForecast(Long siteId, LocalDate target) {
        return loadForecaster.forecast(query.loadDailyHourly(siteId, historyFrom(target), target), target);
    }

    @Observed(name = "energy.ai.forecast.pv")
    public ForecastResult pvForecast(Long siteId, LocalDate target) {
        Site site = query.mustGetSite(siteId);
        return pvForecaster.forecast(query.pvCapacityKw(site),
                query.pvDailyHourly(siteId, historyFrom(target), target), target);
    }

    /**
     * 次日充放电建议；能拿到负荷预测时按净负荷（负荷 − 光伏）封顶放电，拿不到时退回无约束版。
     *
     * <p>站点尚未绑定费率方案 / 方案缺分时时段（0→1 建站后的常见半配置态）属
     * 可预期的「暂无建议」：返回空建议交由前端卡片走空态，不抛业务错误
     * （计费引擎的拒绝语义不受影响——纯函数 resolveWindow 仍要求完整时段）。</p>
     */
    @Observed(name = "energy.ai.forecast.recommend")
    public DispatchOptimizer.Recommendation recommend(Long siteId, LocalDate target) {
        Site site = query.mustGetSite(siteId);
        BigDecimal batteryKw = query.storagePowerKw(site);
        int[] pcts = query.chargeDischargePct(siteId);
        DispatchOptimizer.TouWindow window;
        try {
            window = query.touWindow(siteId);
        } catch (com.energy.common.exception.BusinessException e) {
            // 半配置态：返回空建议，前端卡片走空态（不写错误日志，避免控制台噪音）
            return new DispatchOptimizer.Recommendation(List.of(), List.of(), BigDecimal.ZERO);
        }
        if (window.peakPrice().compareTo(window.valleyPrice()) <= 0) {
            // 单一电价：谷段=峰段=全天，计划会变成全天既充又放且套利为 0，按空态处理
            return new DispatchOptimizer.Recommendation(List.of(), List.of(), BigDecimal.ZERO);
        }
        return dispatchOptimizer.recommend(batteryKw, pcts[0], pcts[1], window, netLoadOrNull(site, target));
    }

    /**
     * 回测：用 target 之前的数据预测 target，与 target 实测逐小时对比。
     */
    @Observed(name = "energy.ai.forecast.accuracy")
    public AccuracyReport accuracy(Long siteId, LocalDate target) {
        LocalDate next = target.plusDays(1);
        Map<LocalDate, Map<Integer, BigDecimal>> loadDaily = query.loadDailyHourly(siteId, historyFrom(target), next);
        ForecastResult load = loadForecaster.forecast(loadDaily, target);
        ForecastAccuracy.Mape loadMape = ForecastAccuracy.mape(load.points(), loadDaily.get(target));

        Site site = query.mustGetSite(siteId);
        Map<LocalDate, Map<Integer, BigDecimal>> pvDaily = query.pvDailyHourly(siteId, historyFrom(target), next);
        ForecastAccuracy.Mape pvMape = new ForecastAccuracy.Mape(null, 0);
        String pvBasis = null;
        if (site.getPvCapacityKw() != null && pvDaily.containsKey(target)) {
            ForecastResult pv = pvForecaster.forecast(site.getPvCapacityKw(), pvDaily, target);
            pvMape = ForecastAccuracy.mape(pv.points(), pvDaily.get(target));
            pvBasis = pv.basis();
        }
        return new AccuracyReport(target, loadMape.value(), load.basis(), loadMape.hours(),
                pvMape.value(), pvBasis, pvMape.hours());
    }

    private List<ForecastPoint> netLoadOrNull(Site site, LocalDate target) {
        ForecastResult load;
        try {
            load = loadForecast(site.getId(), target);
        } catch (com.energy.common.exception.BusinessException e) {
            // 无负荷历史时不阻断建议：退回额定比例放电（与改造前一致）
            return null;
        }
        List<ForecastPoint> pv = site.getPvCapacityKw() == null ? List.of()
                : pvForecast(site.getId(), target).points();
        List<ForecastPoint> net = new ArrayList<>(24);
        for (ForecastPoint p : load.points()) {
            BigDecimal pvKw = pv.stream().filter(x -> x.hour() == p.hour()).map(ForecastPoint::value)
                    .findFirst().orElse(BigDecimal.ZERO);
            net.add(new ForecastPoint(p.hour(), p.value().subtract(pvKw).setScale(2, RoundingMode.HALF_UP)));
        }
        return net;
    }

    private static LocalDate historyFrom(LocalDate target) {
        return target.minusDays(HISTORY_WINDOW_DAYS);
    }
}
