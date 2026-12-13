package com.energy.enterprise.service;

import com.energy.common.exception.BusinessException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 领域对象属性的最小类型校验。
 *
 * <p>按对象类型声明必填字段与类型约束。未登记类型由 {@link DomainModelService} 拦截，
 * 本类只保证已登记类型写入的 JSON 至少能被对应业务读取，不替代领域服务的完整规则。</p>
 */
public final class DomainSchemaValidator {

    private static final Map<String, List<Spec>> OBJECT_SPECS = Map.ofEntries(
            Map.entry("asset/transformer", List.of(
                    number("ratedKva", true, 0, null), number("voltageKv", true, 0, null))),
            Map.entry("asset/breaker", List.of(
                    enums("status", true, "closed", "open"), number("operations", true, 0, null))),
            Map.entry("asset/busbar", List.of(
                    number("voltageKv", true, 0, null), number("ratedCurrentA", true, 0, null))),
            Map.entry("asset/storage_cluster", List.of(
                    number("ratedKwh", true, 0, null), number("socMin", true, 0, 100),
                    number("socMax", true, 0, 100))),
            Map.entry("asset/pcs", List.of(
                    number("ratedKw", true, 0, null), enums("mode", true, "charge", "discharge", "auto"))),
            Map.entry("asset/bms", List.of(
                    number("maxCellVoltage", true, 0, null), number("maxCellTemp", true, -273, null))),
            Map.entry("asset/thermal_node", List.of(
                    number("supplyTempC", true, null, null), number("returnTempC", true, null, null),
                    number("pressureMpa", true, 0, null))),

            Map.entry("market/ancillary_service", List.of(
                    text("market", true, 1, 64), enums("product", true, "frequency", "reserve", "ramp"))),
            Map.entry("market/capacity_market", List.of(
                    number("obligationKw", true, 0, null), text("deliveryWindow", true, 1, 128))),
            Map.entry("market/iso_protocol", List.of(
                    text("iso", true, 1, 64), text("submitWindow", true, 1, 128))),
            Map.entry("market/baseline_method", List.of(
                    text("method", true, 1, 64), number("sampleWindowDays", true, 1, null))),

            Map.entry("finance/receivable", List.of(
                    number("amount", true, null, null), text("currency", true, 3, 3), date("dueDate", true))),
            Map.entry("finance/payable", List.of(
                    number("amount", true, null, null), text("currency", true, 3, 3), date("dueDate", true))),
            Map.entry("finance/gl_account", List.of(text("code", true, 1, 64), text("name", true, 1, 128))),
            Map.entry("finance/tax_rule", List.of(
                    text("taxCode", true, 1, 64), number("rate", true, 0, 1))),
            Map.entry("finance/fx_rate", List.of(
                    text("currency", true, 3, 3), number("rate", true, 0, null), date("effectiveDate", true))),
            Map.entry("finance/period", List.of(
                    text("period", true, 7, 7), enums("status", true, "open", "closed"))),

            Map.entry("control/interlock", List.of(
                    text("field", true, 1, 128),
                    enums("operator", true, "equals", "not_equals", "gt", "gte", "lt", "lte", "in"),
                    text("expected", true, 1, 255),
                    enums("action", true, "allow", "block"))),
            Map.entry("control/device_capability", List.of(
                    number("deviceId", true, 0, null))),
            Map.entry("control/batch_plan", List.of(
                    text("name", true, 1, 128), text("strategy", true, 1, 128))),

            Map.entry("ota/firmware", List.of(
                    text("version", true, 1, 64), pattern("sha256", true, "[0-9a-fA-F]{64}"))),
            Map.entry("ota/rollout_window", List.of(
                    text("startAt", true, 1, 40), text("endAt", true, 1, 40),
                    number("ratio", true, 0, 100))),
            Map.entry("ota/certificate", List.of(
                    text("serial", true, 1, 128), text("expiresAt", true, 1, 40))),

            Map.entry("data_quality/sensor_drift", List.of(
                    text("metric", true, 1, 128), number("driftPct", true, null, null))),
            Map.entry("data_quality/calibration", List.of(
                    text("metric", true, 1, 128), text("calibratedAt", true, 1, 40))),
            Map.entry("data_quality/completeness_rule", List.of(
                    text("metric", true, 1, 128), number("minCompletenessPct", true, 0, 100))),

            Map.entry("energy/enthalpy", List.of(
                    enums("medium", true, "steam", "hot_water"), number("temperatureC", true, null, null),
                    number("pressureMpa", true, 0, null))),
            Map.entry("energy/network_loss", List.of(number("lossPct", true, 0, 100))),
            Map.entry("energy/equipment_efficiency", List.of(number("efficiency", true, 0, 1))),

            Map.entry("ai/feature_set", List.of(text("name", true, 1, 128), text("version", true, 1, 64))),
            Map.entry("ai/training_run", List.of(
                    text("algorithm", true, 1, 64),
                    enums("status", true, "queued", "running", "succeeded", "failed"))),
            Map.entry("ai/inference_service", List.of(
                    text("modelVersion", true, 1, 64), text("endpoint", true, 1, 255))),
            Map.entry("ai/experiment", List.of(text("name", true, 1, 128), text("variant", true, 1, 64))),

            Map.entry("integration/erp", List.of(
                    text("systemCode", true, 1, 64), text("endpoint", true, 1, 255))),
            Map.entry("integration/scada", List.of(
                    text("protocol", true, 1, 64), text("endpoint", true, 1, 255))),
            Map.entry("integration/grid_dispatch", List.of(
                    text("iso", true, 1, 64), text("endpoint", true, 1, 255))),
            Map.entry("integration/aggregator", List.of(
                    text("name", true, 1, 128), text("endpoint", true, 1, 255))),
            Map.entry("integration/external_service", List.of(
                    text("systemCode", true, 1, 64), text("endpoint", true, 1, 255)))
    );

    private static final Map<String, List<Spec>> RELATION_SPECS = Map.of(
            "asset/electrical_connection", List.of(enums("phase", false, "A", "B", "C", "ABC", "N")),
            "finance/gl_entry", List.of(
                    number("amount", true, null, null), text("currency", true, 3, 3),
                    text("debitAccount", true, 1, 64), text("creditAccount", true, 1, 64)),
            "control/control_step", List.of(number("order", true, 0, null)),
            "ota/download_step", List.of(number("offset", true, 0, null), number("length", true, 0, null)),
            "energy/energy_balance", List.of(number("conversionFactor", true, 0, null)),
            "ai/data_feedback", List.of(text("datasetCode", true, 1, 128))
    );

    private DomainSchemaValidator() {
    }

    public static void validateObject(String domain, String objectType, Map<String, Object> attributes) {
        validate(OBJECT_SPECS.get(domain + "/" + objectType), attributes, "object");
    }

    public static void validateRelation(String domain, String relationType, Map<String, Object> attributes) {
        validate(RELATION_SPECS.get(domain + "/" + relationType), attributes, "relation");
    }

    private static void validate(List<Spec> specs, Map<String, Object> attributes, String kind) {
        if (specs == null) {
            return;
        }
        Map<String, Object> values = attributes == null ? Map.of() : attributes;
        for (Spec spec : specs) {
            Object value = values.get(spec.field());
            if (value == null) {
                if (spec.required()) {
                    throw new BusinessException("领域" + kind + "缺少必填属性: " + spec.field());
                }
                continue;
            }
            spec.validate(value);
        }
    }

    private record Spec(String field, boolean required, Kind kind, Set<String> allowed,
                        BigDecimal min, BigDecimal max, Integer minLength, Integer maxLength, String pattern) {
        void validate(Object value) {
            switch (kind) {
                case TEXT -> {
                    String text = String.valueOf(value);
                    if (minLength != null && text.length() < minLength
                            || maxLength != null && text.length() > maxLength) {
                        throw new BusinessException("属性 " + field + " 长度非法");
                    }
                    if (pattern != null && !text.matches(pattern)) {
                        throw new BusinessException("属性 " + field + " 格式非法");
                    }
                }
                case NUMBER -> {
                    BigDecimal number = parseNumber(value);
                    if (min != null && number.compareTo(min) < 0 || max != null && number.compareTo(max) > 0) {
                        throw new BusinessException("属性 " + field + " 超出允许范围");
                    }
                }
                case ENUM -> {
                    if (!allowed.contains(String.valueOf(value))) {
                        throw new BusinessException("属性 " + field + " 必须是 " + allowed);
                    }
                }
                case DATE -> {
                    try {
                        LocalDate.parse(String.valueOf(value));
                    } catch (DateTimeParseException e) {
                        throw new BusinessException("属性 " + field + " 必须是 yyyy-MM-dd");
                    }
                }
            }
        }
    }

    private enum Kind { TEXT, NUMBER, ENUM, DATE }

    private static BigDecimal parseNumber(Object value) {
        if (!(value instanceof Number) && !(value instanceof String text && text.matches("-?\\d+(\\.\\d+)?"))) {
            throw new BusinessException("属性必须是数值");
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException e) {
            throw new BusinessException("属性必须是数值");
        }
    }

    private static Spec text(String field, boolean required, int minLength, int maxLength) {
        return new Spec(field, required, Kind.TEXT, null, null, null, minLength, maxLength, null);
    }

    private static Spec number(String field, boolean required, Number min, Number max) {
        return new Spec(field, required, Kind.NUMBER, null,
                min == null ? null : new BigDecimal(min.toString()),
                max == null ? null : new BigDecimal(max.toString()), null, null, null);
    }

    private static Spec enums(String field, boolean required, String... values) {
        return new Spec(field, required, Kind.ENUM, Set.of(values), null, null, null, null, null);
    }

    private static Spec date(String field, boolean required) {
        return new Spec(field, required, Kind.DATE, null, null, null, null, null, null);
    }

    private static Spec pattern(String field, boolean required, String pattern) {
        return new Spec(field, required, Kind.TEXT, null, null, null, 1, 256, pattern);
    }
}
