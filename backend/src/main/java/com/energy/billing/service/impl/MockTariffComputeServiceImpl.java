package com.energy.billing.service.impl;

import com.energy.billing.service.ITariffComputeService;
import com.energy.billing.service.TouComputeResult;
import com.energy.tariff.engine.IntervalEnergy;
import com.energy.tariff.engine.TariffPeriod;
import com.energy.tariff.engine.TouBillResult;
import com.energy.tariff.engine.TouTariffEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * mock 计费实现（对账参照物）：硬编码分时方案 + 假设负荷曲线。
 *
 * <p>真实实现为 device 模块 {@code TelemetryTariffComputeServiceImpl}（@Primary）。
 * 本类保留用于对账差异比对，不再注册为 Spring Bean。</p>
 */
public class MockTariffComputeServiceImpl implements ITariffComputeService {

    private static final Logger log = LoggerFactory.getLogger(MockTariffComputeServiceImpl.class);

    /** 需量电价：38 元/kW */
    public static final BigDecimal DEMAND_PRICE_PER_KW = new BigDecimal("38");

    private final TouTariffEngine engine = new TouTariffEngine();

    /**
     * 构造 mock 计算服务（标准广东工商业两段制电价时段示例）。
     */
    public MockTariffComputeServiceImpl() {
    }

    @Override
    public TouComputeResult compute(Long siteId, LocalDate date) {
        log.info("[mock] compute siteId={} date={}", siteId, date);

        List<TariffPeriod> periods = defaultPeriods();
        List<IntervalEnergy> intervals = mockIntervals(date);

        TouBillResult r = engine.calculate(periods, intervals);

        // mock 最大需量：取当日各小时功率峰值（kWh 即 1h 功率）的 0.8 倍，便于演示
        double maxDemand = intervals.stream().mapToDouble(IntervalEnergy::kwh).max().orElse(0.0) * 0.8;

        return new TouComputeResult(
                round2(r.peakKwh()),
                round2(r.flatKwh()),
                round2(r.valleyKwh()),
                r.energyFee(),
                round2(maxDemand),
                DEMAND_PRICE_PER_KW
        );
    }

    /**
     * 默认分时时段：峰 8-11、18-21；平 7-8、11-18、21-23；谷 23-次日7。
     *
     * @return 时段列表
     */
    private List<TariffPeriod> defaultPeriods() {
        List<TariffPeriod> list = new ArrayList<>();
        list.add(new TariffPeriod("peak", LocalTime.of(8, 0), LocalTime.of(11, 0), new BigDecimal("1.20")));
        list.add(new TariffPeriod("flat", LocalTime.of(7, 0), LocalTime.of(8, 0), new BigDecimal("0.70")));
        list.add(new TariffPeriod("flat", LocalTime.of(11, 0), LocalTime.of(18, 0), new BigDecimal("0.70")));
        list.add(new TariffPeriod("peak", LocalTime.of(18, 0), LocalTime.of(21, 0), new BigDecimal("1.20")));
        list.add(new TariffPeriod("flat", LocalTime.of(21, 0), LocalTime.of(23, 0), new BigDecimal("0.70")));
        list.add(new TariffPeriod("valley", LocalTime.of(23, 0), LocalTime.of(23, 59), new BigDecimal("0.30")));
        list.add(new TariffPeriod("valley", LocalTime.of(0, 0), LocalTime.of(7, 0), new BigDecimal("0.30")));
        return list;
    }

    /**
     * 生成 24 小时 mock 区间电量（早/晚高峰偏高，午间平，夜间低）。
     *
     * @param date 日期
     * @return 区间电量列表
     */
    private List<IntervalEnergy> mockIntervals(LocalDate date) {
        double[] profile = {
                4, 4, 3, 3, 3, 4,           // 0-6
                8, 12,                       // 6-8
                18, 20, 20,                  // 8-11 峰
                15, 14, 14, 14, 14, 14, 14, // 11-18 平
                18, 20, 20,                  // 18-21 峰
                12, 8,                       // 21-23
                5                            // 23
        };
        List<IntervalEnergy> list = new ArrayList<>(profile.length);
        for (int h = 0; h < 24; h++) {
            list.add(new IntervalEnergy(LocalDateTime.of(date, LocalTime.of(h, 0)), profile[h]));
        }
        return list;
    }

    private static double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
