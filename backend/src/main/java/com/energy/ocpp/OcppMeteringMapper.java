package com.energy.ocpp;

import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.service.DeviceInstanceService;
import com.energy.device.thingmodel.ThingPointMapFacade;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * OCPP MeterValues → 项目遥测指标映射。
 *
 * <p>显式物模型短码优先、内置 Measurand 表回落；未知指标丢弃并计数，禁止猜测。
 * 电量按 OCPP 默认 Wh 口径 ÷1000 转 kWh 并应用 {@code unitOfMeasure.multiplier}；
 * 其余量（W、%、V、A 等）保留原值。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OcppMeteringMapper {

    /** 内置回落表：OCPP Measurand → 项目 metric。 */
    private static final Map<String, String> BUILTIN_METRICS = Map.ofEntries(
            Map.entry("Energy.Active.Import.Register", "chargeKwh"),
            Map.entry("Energy.Active.Export.Register", "exportEnergyKwh"),
            Map.entry("Energy.Reactive.Import.Register", "reactiveEnergyKwh"),
            Map.entry("Energy.Reactive.Export.Register", "reactiveExportEnergyKwh"),
            Map.entry("Power.Active.Import", "activePower"),
            Map.entry("Power.Active.Export", "exportActivePower"),
            Map.entry("Power.Reactive.Import", "reactivePower"),
            Map.entry("Power.Factor", "powerFactor"),
            Map.entry("Current.Import", "current"),
            Map.entry("Current.Export", "exportCurrent"),
            Map.entry("Voltage", "voltage"),
            Map.entry("Frequency", "frequency"),
            Map.entry("SoC", "soc"),
            Map.entry("Temperature", "temperature")
    );

    /** 与 TelemetryService.validateFrame 一致的 metric 约束。 */
    private static final Pattern METRIC_PATTERN = Pattern.compile("[A-Za-z0-9_.]+");
    private static final int MAX_METRIC_LENGTH = 64;
    private static final int MAX_MULTIPLIER = 12;
    private static final String DEFAULT_MEASURAND = "Energy.Active.Import.Register";

    private final ThingPointMapFacade thingPointMapFacade;
    private final DeviceInstanceService deviceInstanceService;

    /** 未知/非法采样累计丢弃数（运维可观测，避免静默丢帧）。 */
    private final AtomicLong droppedSamples = new AtomicLong();

    /**
     * 转换 MeterValues 的 meterValue 数组。
     *
     * @param ctx             会话上下文（提供 sn 与租户）
     * @param meterValueArray Request.meterValue 数组节点
     * @return 可直接交给 {@code TelemetryService.report(req)} 的列表
     */
    public List<TelemetryReportRequest> map(OcppContext ctx, JsonNode meterValueArray) {
        List<TelemetryReportRequest> result = new ArrayList<>();
        if (ctx == null || meterValueArray == null || !meterValueArray.isArray()) {
            return result;
        }

        Map<String, String> explicit = loadExplicitMap(ctx);
        for (JsonNode meterValue : meterValueArray) {
            if (meterValue == null || !meterValue.isObject()) {
                dropped("non-object meterValue");
                continue;
            }
            String timestamp = OcppRequestHandler.text(meterValue, "timestamp");
            JsonNode sampledValues = meterValue.get("sampledValue");
            if (sampledValues == null || !sampledValues.isArray()) {
                dropped("missing sampledValue");
                continue;
            }
            for (JsonNode sampled : sampledValues) {
                TelemetryReportRequest request = toRequest(ctx, explicit, sampled, timestamp);
                if (request != null) {
                    result.add(request);
                }
            }
        }
        return result;
    }

    /**
     * 单位换算：value × 10^multiplier；Wh → kWh 时再 ÷1000。
     *
     * @param value      原值
     * @param unit       单位（能量读数缺省应传 "Wh"）；null/空表示不换算
     * @param multiplier OCPP 指数，越界时钳制到 ±12 防 BigDecimal 指数爆炸
     * @return 换算后的值
     */
    public BigDecimal normalize(BigDecimal value, String unit, Integer multiplier) {
        if (value == null) {
            return null;
        }
        int exponent = multiplier == null ? 0 : Math.max(-MAX_MULTIPLIER, Math.min(MAX_MULTIPLIER, multiplier));
        BigDecimal scaled = value.multiply(BigDecimal.TEN.pow(exponent));
        if (unit == null || unit.isBlank()) {
            return scaled;
        }
        if ("Wh".equalsIgnoreCase(unit)) {
            return scaled.divide(BigDecimal.valueOf(1000L), 6, RoundingMode.HALF_UP);
        }
        return scaled;
    }

    /**
     * 累计丢弃采样数。
     *
     * @return 丢弃数量
     */
    public long droppedCount() {
        return droppedSamples.get();
    }

    /** 显式短码映射优先；产品/物模型不可用时回落内置表。 */
    private Map<String, String> loadExplicitMap(OcppContext ctx) {
        try {
            DeviceInstance device = deviceInstanceService.getBySn(ctx.sn());
            if (device == null || device.getProductId() == null) {
                return Map.of();
            }
            return thingPointMapFacade.shortCodeMap(device.getProductId());
        } catch (RuntimeException e) {
            log.debug("event=ocpp.meter.explicit_map.failed cp={} cause={}",
                    OcppLogSanitizer.cpId(ctx.chargePointId()), e.getClass().getSimpleName());
            return Map.of();
        }
    }

    /** 单个 sampledValue → 遥测请求；不可映射返回 null 并计数。 */
    private TelemetryReportRequest toRequest(OcppContext ctx, Map<String, String> explicit,
                                             JsonNode sampled, String timestamp) {
        if (sampled == null || !sampled.isObject()) {
            dropped("non-object sampledValue");
            return null;
        }
        String measurand = OcppRequestHandler.text(sampled, "measurand");
        if (measurand == null || measurand.isBlank()) {
            measurand = DEFAULT_MEASURAND;
        }
        String metric = explicit.get(measurand);
        if (metric == null || metric.isBlank()) {
            metric = BUILTIN_METRICS.get(measurand);
        }
        if (metric == null || metric.isBlank() || metric.length() > MAX_METRIC_LENGTH
                || !METRIC_PATTERN.matcher(metric).matches()) {
            dropped("unknown measurand: " + measurand);
            return null;
        }
        BigDecimal value = OcppRequestHandler.decimalValue(sampled, "value");
        if (value == null) {
            dropped("missing value: " + measurand);
            return null;
        }
        JsonNode unitNode = sampled.get("unitOfMeasure");
        String unit = OcppRequestHandler.text(unitNode, "unit");
        Integer multiplier = OcppRequestHandler.intValue(unitNode, "multiplier", 0);
        // OCPP 电量单位缺省为 Wh：能量类指标未显式给单位时按 Wh 换算
        boolean energy = measurand.startsWith("Energy.");
        if (energy && (unit == null || unit.isBlank())) {
            unit = "Wh";
        }
        if (energy && !("Wh".equalsIgnoreCase(unit) || "kWh".equalsIgnoreCase(unit))) {
            dropped("unsupported energy unit: " + unit);
            return null;
        }
        BigDecimal normalized = normalize(value, unit, multiplier);
        if (normalized == null) {
            dropped("normalize failed: " + measurand);
            return null;
        }

        TelemetryReportRequest request = new TelemetryReportRequest();
        request.setSn(ctx.sn());
        request.setMetric(metric);
        request.setValue(normalized);
        request.setTs(timestamp);
        return request;
    }

    /** 丢弃计数 + 低频调试日志（不打印 payload 原文）。 */
    private void dropped(String reason) {
        long count = droppedSamples.incrementAndGet();
        if (count == 1 || count % 100 == 0) {
            log.debug("event=ocpp.meter.sample.dropped count={} reason={}",
                    count, OcppLogSanitizer.excerpt(reason, 64));
        }
    }
}
