package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.billing.service.ITariffComputeService;
import com.energy.billing.service.TouComputeResult;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.energy.tariff.engine.IntervalEnergy;
import com.energy.tariff.engine.TouBillResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 真实计费实现：从 device_telemetry 聚合站点日电表电量，交 tariff 模块按 DB 费率方案计算。
 *
 * <p>口径（对账确认后生效）：</p>
 * <ul>
 *   <li>电量：站点下「电表类产品」设备 importKwh 累计读数，<b>分设备</b>逐小时差分
 *       （禁止跨电表读数互相差分，换表/多表站点不串数）；</li>
 *   <li>增量归属：每对读数的增量（本桶末读数 − 上桶末读数）归属到<b>读数时间所在桶</b>——
 *       桶 h 的增量 = last(h) − last(h−1)，last(h) 为时间落在 [h:00, (h+1):00) 的最新读数。
 *       当日首读数作为基线不产增量（与旧口径一致，当日总增量 = 末读数 − 首读数）；
 *       若存在次日 00:00 读数，其与末桶读数的差记入 hour 23；若无次日 00:00 读数，
 *       按平均小时增量 × 剩余小时数估算尾段电量，<b>全记入末桶</b>（无法估算时按 0，
 *       宁可少计不可多计）；</li>
 *   <li>负增量（换表/迟到数据）钳 0；</li>
 *   <li>需量：当日站点设备 activePower 最大读数（kW）；</li>
 *   <li>费率：tariff 模块按 siteId 生效方案计算，无站点方案回退 siteId=0 默认方案；</li>
 *   <li>需量电价：快照与费率表均缺时 log.warn 并回退默认 38 元/kW（行为兼容但可观测）。</li>
 * </ul>
 */
@Slf4j
@Primary
@Service
@RequiredArgsConstructor
public class TelemetryTariffComputeServiceImpl implements ITariffComputeService {

    private final JdbcTemplate jdbcTemplate;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final ProductTemplateMapper productTemplateMapper;
    private final com.energy.tariff.service.ITariffComputeService tariffComputeService;
    private final com.energy.tariff.service.TariffQueryService tariffQueryService;
    private final org.springframework.beans.factory.ObjectProvider<com.energy.tariff.service.TariffSnapshotProvider> snapshotProvider;

    @Override
    public TouComputeResult compute(Long siteId, LocalDate date) {
        LocalDateTime dayStart = date.atStartOfDay();
        LocalDateTime dayEnd = date.plusDays(1).atStartOfDay();

        // 1. 站点电表 SN 列表（product category = meter）
        List<String> meterSns = findMeterSns(siteId);

        // 2. 电表集合变化守卫（P2 修复）：重算经 supersede 链替换原单，而 findMeterSns 实时取
        // 自 device_instance（逻辑删过滤）——删除电表后重算历史日会静默缩水并覆盖原正确账单。
        // 原单有值而本次无表 → 拒绝而非覆盖；本次无表但原单本就为 0（无表站点）→ 放行（首次生成/口径未变）。
        if (meterSns.isEmpty() && hasActiveBillWithEnergy(siteId, date)) {
            throw new com.energy.common.exception.BusinessException(
                    409, "站点已无可用电表，重算会把历史账单静默置零并替换原单，已拒绝；"
                    + "如确需重算请先核对电表变更");
        }

        // 3. 逐小时 importKwh 增量 → 区间电量
        List<IntervalEnergy> intervals = buildHourlyIntervals(meterSns, dayStart);

        // 3. tariff 模块按 DB 费率方案计算峰平谷与电度电费 + 需量电价（账期日口径）
        TouBillResult bill = tariffComputeService.calculateTou(siteId, date, intervals);
        BigDecimal demandPrice = queryDemandPrice(siteId, date);

        // 4. 当日最大需量：activePower 峰值
        double maxDemand = queryMaxMetric(meterSns, "activePower", dayStart, dayEnd);

        log.info("real tariff compute siteId={} date={} meterSns={} peak={} flat={} valley={} fee={} maxDemand={}",
                siteId, date, meterSns.size(), bill.peakKwh(), bill.flatKwh(), bill.valleyKwh(),
                bill.energyFee(), maxDemand);

        return new TouComputeResult(
                round2(bill.peakKwh()),
                round2(bill.flatKwh()),
                round2(bill.valleyKwh()),
                bill.energyFee(),
                round2(maxDemand),
                demandPrice);
    }

    /**
     * 需量电价：优先快照（与电度电费同快照，口径一致），无快照回退
     * tariff_demand 活表 max 类型价；均缺时 log.warn 并回退默认 38 元/kW
     * （行为兼容但可观测——对账表可据此甄别兜底行）。
     */
    private BigDecimal queryDemandPrice(Long siteId, LocalDate date) {
        var snap = snapshotProvider.stream().findFirst()
                .map(p -> p.findForDate(siteId, date)).orElse(null);
        if (snap != null && snap.demandPricePerKw() != null) {
            return snap.demandPricePerKw();
        }
        var scheme = tariffQueryService.findEffectiveScheme(siteId, date);
        if (scheme == null) {
            log.warn("需量电价快照与费率方案均缺, 回退默认 {} 元/kW: siteId={} date={}",
                    TouComputeResult.DEFAULT_DEMAND_PRICE, siteId, date);
            return TouComputeResult.DEFAULT_DEMAND_PRICE;
        }
        var demand = jdbcTemplate.query(
                "SELECT price_per_kw FROM tariff_demand WHERE scheme_id = ? AND demand_type = 'max' LIMIT 1",
                (rs, i) -> rs.getBigDecimal("price_per_kw"), scheme.getId());
        if (demand.isEmpty()) {
            log.warn("费率方案无需量配置, 回退默认 {} 元/kW: siteId={} date={} schemeId={}",
                    TouComputeResult.DEFAULT_DEMAND_PRICE, siteId, date, scheme.getId());
            return TouComputeResult.DEFAULT_DEMAND_PRICE;
        }
        return demand.get(0);
    }

    /**
     * 站点下电表类设备 SN。
     */
    private List<String> findMeterSns(Long siteId) {
        List<ProductTemplate> meterProducts = productTemplateMapper.selectList(
                new LambdaQueryWrapper<ProductTemplate>().eq(ProductTemplate::getCategory, "meter"));
        if (meterProducts.isEmpty()) {
            return List.of();
        }
        List<Long> productIds = meterProducts.stream().map(ProductTemplate::getId).toList();
        return deviceInstanceMapper.selectList(new LambdaQueryWrapper<DeviceInstance>()
                        .eq(DeviceInstance::getSiteId, siteId)
                        .in(DeviceInstance::getProductId, productIds))
                .stream().map(DeviceInstance::getSn).toList();
    }

    /**
     * 累计读数分设备逐小时差分：每对读数增量归属到读数时间所在桶（见类注释口径），
     * 各电表独立差分后按小时求和——禁止跨电表读数互相差分。
     */
    private List<IntervalEnergy> buildHourlyIntervals(List<String> sns, LocalDateTime dayStart) {
        List<IntervalEnergy> intervals = new ArrayList<>(24);
        if (sns.isEmpty()) {
            return intervals;
        }
        String placeholders = String.join(",", sns.stream().map(s -> "?").toList());
        // 参数序与 SQL 占位符一致：IN(sns...) -> time >= start -> time <= end
        Object[] params = new Object[sns.size() + 2];
        System.arraycopy(sns.toArray(), 0, params, 0, sns.size());
        params[sns.size()] = dayStart;
        params[sns.size() + 1] = dayStart.plusDays(1);  // <= 闭区间（24:00 读数参与 hour23 增量）

        // 含 24:00 读数（闭区间）；按 device_sn, time 排序，分组后各表独立差分
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT device_sn, time, value FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = 'importKwh' "
                        + "AND time >= ? AND time <= ? ORDER BY device_sn, time",
                params);

        // 分设备（LinkedHashMap 保序），组内时间升序
        Map<String, List<TelemetryPoint>> perMeter = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Object v = row.get("value");
            if (!(v instanceof BigDecimal bd)) {
                continue;
            }
            perMeter.computeIfAbsent(String.valueOf(row.get("device_sn")), k -> new ArrayList<>())
                    .add(new TelemetryPoint(((java.sql.Timestamp) row.get("time")).toLocalDateTime(), bd));
        }

        // 各电表独立差分后按小时叠加
        double[] hourly = new double[24];
        for (List<TelemetryPoint> points : perMeter.values()) {
            double[] part = diffPerMeter(points, dayStart);
            for (int h = 0; h < 24; h++) {
                hourly[h] += part[h];
            }
        }
        for (int h = 0; h < 24; h++) {
            intervals.add(new IntervalEnergy(
                    LocalDateTime.of(dayStart.toLocalDate(), LocalTime.of(h, 0)), hourly[h]));
        }
        return intervals;
    }

    /**
     * 单块电表的逐小时增量（纯函数，便于单测）。
     *
     * <p>增量归属口径：桶 h 的增量 = last(h) − last(h−1)，last(h) 为时间落在
     * [h:00, (h+1):00) 的最新读数；增量记入<b>读数时间所在桶</b>（旧口径按「窗口末读数
     * − 上一窗口末读数」归属，存在一小时偏移且末桶恒 0，已修正）。当日首读数为基线
     * 不产增量。次日 00:00 读数（若有）与末桶读数的差记入 hour 23；若无次日 00:00
     * 读数，按「(末桶读数 − 当日首读数) / 已覆盖小时数」的平均小时增量 × 剩余小时数
     * （24 − 末桶小时）估算尾段电量，全记入末桶（单桶无法估算时按 0——宁可少计）。
     * 负增量（换表/迟到）钳 0。</p>
     *
     * @param points   单表读数（时间升序，窗口 [dayStart, dayEnd] 闭区间）
     * @param dayStart 当日 00:00
     * @return 24 小时增量（kWh，下标 = 小时）
     */
    static double[] diffPerMeter(List<TelemetryPoint> points, LocalDateTime dayStart) {
        double[] out = new double[24];
        LocalDateTime dayEnd = dayStart.plusDays(1);
        BigDecimal[] last = new BigDecimal[24];
        java.util.Arrays.fill(last, null);
        BigDecimal endReading = null; // 恰好 24:00 的读数（次日电表 0 点抄表）
        for (TelemetryPoint p : points) {
            if (!p.time().isBefore(dayEnd)) {
                // ORDER BY time 升序：同刻多读数取最新
                endReading = p.value();
                continue;
            }
            long seconds = java.time.Duration.between(dayStart, p.time()).getSeconds();
            int h = (int) (seconds / 3600);
            if (h < 0 || h > 23) {
                continue;
            }
            last[h] = p.value();
        }

        BigDecimal prev = null;
        int firstBucket = -1;
        int lastBucket = -1;
        for (int h = 0; h < 24; h++) {
            if (last[h] == null) {
                continue;
            }
            if (prev != null) {
                double delta = last[h].subtract(prev).doubleValue();
                out[h] += Math.max(0, delta);
            } else {
                firstBucket = h; // 当日首读数为基线，不产增量
            }
            prev = last[h];
            lastBucket = h;
        }

        if (prev == null) {
            return out; // 全日无桶内读数，全 0
        }

        if (endReading != null) {
            // 次日 00:00 读数存在：末桶之后的增量记入 hour 23
            out[23] += Math.max(0, endReading.subtract(prev).doubleValue());
        } else if (lastBucket > firstBucket) {
            // 无次日 00:00 读数：按平均小时增量估算末读数到 24:00 的尾段，全记入末桶
            // （剩余小时数 = 24 − 末桶小时，覆盖末桶内末读数之后的残余时间）
            double measured = prev.subtract(last[firstBucket]).doubleValue();
            int coveredHours = lastBucket - firstBucket;
            double tail = Math.max(0, measured) / coveredHours * (24 - lastBucket);
            out[lastBucket] += tail;
        }
        return out;
    }

    /** 电表读数点（值对象，差分纯函数用） */
    record TelemetryPoint(java.time.LocalDateTime time, BigDecimal value) {
    }

    /**
     * 当日某指标最大读数（需量口径），无数据返回 0。
     */
    private double queryMaxMetric(List<String> sns, String metric, LocalDateTime start, LocalDateTime end) {
        if (sns.isEmpty()) {
            return 0;
        }
        String placeholders = String.join(",", sns.stream().map(s -> "?").toList());
        // 参数序与 SQL 占位符一致：IN(sns...) -> metric -> time >= start -> time < end
        Object[] params = new Object[sns.size() + 3];
        System.arraycopy(sns.toArray(), 0, params, 0, sns.size());
        params[sns.size()] = metric;
        params[sns.size() + 1] = start;
        params[sns.size() + 2] = end;
        Double max = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(value), 0) FROM device_telemetry "
                        + "WHERE device_sn IN (" + placeholders + ") AND metric = ? AND time >= ? AND time < ?",
                Double.class, params);
        return max == null ? 0 : max;
    }

    private static double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    /**
     * 该站点该日是否已有非零电量的活跃日账单（电表变更守卫的比较基准）。
     *
     * @param siteId 站点
     * @param date   账期日
     * @return true = 原单有实质金额，重算置零属静默缩水
     */
    private boolean hasActiveBillWithEnergy(Long siteId, LocalDate date) {
        Integer cnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(1) FROM bill_daily WHERE site_id = ? AND bill_date = ? "
                        + "AND status = 'active' AND total_fee > 0",
                Integer.class, siteId, date);
        return cnt != null && cnt > 0;
    }
}
