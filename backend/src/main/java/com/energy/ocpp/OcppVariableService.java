package com.energy.ocpp;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.exception.BusinessException;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.service.DeviceInstanceService;
import com.energy.device.thingmodel.ThingPointMapFacade;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * GetVariables / SetVariables 远程配置：变量 → 项目 metric 双向映射 + 未知变量 fail-closed。
 *
 * <p>显式物模型短码优先、内置标准变量表回落；映射不到返回 UnknownVariable，
 * 不向桩发送猜测的变量。CSMS 只下发 + 留审计，设备侧持久化由桩负责。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OcppVariableService {

    /** OCPP 2.0.1 标准变量 → 项目 metric 的回落表（只含本平台已识别语义）。 */
    private static final Map<String, String> BUILTIN_VARIABLES = Map.ofEntries(
            Map.entry("Reader", "reader"),
            Map.entry("AuthorizeRemoteTxRequests", "authorizeRemoteTxRequests"),
            Map.entry("MeterValueSampleInterval", "meterValueSampleInterval"),
            Map.entry("HeartbeatInterval", "heartbeatInterval"),
            Map.entry("ClockAlignedDataInterval", "clockAlignedDataInterval")
    );

    private static final String UNKNOWN_VARIABLE = "UnknownVariable";

    private final OcppRemoteCommandService remote;
    private final ThingPointMapFacade thingPointMapFacade;
    private final DeviceInstanceService deviceInstanceService;
    private final ObjectMapper objectMapper;

    /**
     * GetVariables：先本地映射校验，未映射项直接回 UnknownVariable；其余下发桩。
     *
     * @param deviceId 设备ID
     * @param request  GetVariablesRequest 形态（getVariableData 数组）
     * @return 合并后的 GetVariablesResponse payload
     */
    public JsonNode getVariables(Long deviceId, JsonNode request) {
        JsonNode items = requireItems(request, "getVariableData");
        Long productId = productIdOf(deviceId);
        ObjectNode outbound = objectMapper.createObjectNode();
        ArrayNode sendList = outbound.putArray("getVariableData");
        ArrayNode localResults = objectMapper.createArrayNode();

        for (JsonNode item : items) {
            String variableName = variableName(item);
            String metric = toMetric(variableName, productId);
            if (metric == null) {
                localResults.add(unknownResult(item));
                continue;
            }
            ObjectNode data = objectMapper.createObjectNode();
            data.set("component", item.path("component").deepCopy());
            data.set("variable", item.path("variable").deepCopy());
            copyText(item, data, "attributeType");
            sendList.add(data);
        }

        ArrayNode merged = objectMapper.createArrayNode();
        merged.addAll(localResults);
        if (!sendList.isEmpty()) {
            JsonNode stationResponse = remote.send(deviceId, "GetVariables", outbound);
            JsonNode stationResults = stationResponse.path("getVariableResult");
            if (stationResults.isArray()) {
                merged.addAll((ArrayNode) stationResults);
            }
        }
        ObjectNode response = objectMapper.createObjectNode();
        response.set("getVariableResult", merged);
        return response;
    }

    /**
     * SetVariables：本地映射校验 + 旧值best-effort读取 + 下发 + 审计 + 结果合并。
     *
     * @param deviceId 设备ID
     * @param request  SetVariablesRequest 形态（setVariableData 数组）
     * @return 合并后的 SetVariablesResponse payload
     */
    public JsonNode setVariables(Long deviceId, JsonNode request) {
        JsonNode items = requireItems(request, "setVariableData");
        Long productId = productIdOf(deviceId);
        ObjectNode outbound = objectMapper.createObjectNode();
        ArrayNode sendList = outbound.putArray("setVariableData");
        ArrayNode localResults = objectMapper.createArrayNode();
        Map<String, String> requested = new LinkedHashMap<>();

        for (JsonNode item : items) {
            String variableName = variableName(item);
            String metric = toMetric(variableName, productId);
            if (metric == null) {
                localResults.add(unknownResult(item));
                continue;
            }
            if (!item.hasNonNull("attributeValue")) {
                throw new BusinessException(400, "attributeValue 必填: " + variableName);
            }
            ObjectNode data = objectMapper.createObjectNode();
            data.set("component", item.path("component").deepCopy());
            data.set("variable", item.path("variable").deepCopy());
            copyText(item, data, "attributeType");
            data.put("attributeValue", item.get("attributeValue").asText());
            sendList.add(data);
            requested.put(locationKey(item), item.get("attributeValue").asText());
        }

        ArrayNode merged = objectMapper.createArrayNode();
        merged.addAll(localResults);
        if (!sendList.isEmpty()) {
            Map<String, String> oldValues = readOldValues(deviceId, sendList);
            JsonNode stationResponse = remote.send(deviceId, "SetVariables", outbound);
            JsonNode stationResults = stationResponse.path("setVariableResult");
            if (stationResults.isArray()) {
                merged.addAll((ArrayNode) stationResults);
            }
            auditSet(deviceId, oldValues, requested, stationResults);
        }
        ObjectNode response = objectMapper.createObjectNode();
        response.set("setVariableResult", merged);
        return response;
    }

    /** 设计文档签名：以会话上下文调用 GetVariables。 */
    public JsonNode getVariables(OcppContext ctx, JsonNode request) {
        return getVariables(ctx == null ? null : ctx.deviceId(), request);
    }

    /** 设计文档签名：以会话上下文调用 SetVariables。 */
    public JsonNode setVariables(OcppContext ctx, JsonNode request) {
        return setVariables(ctx == null ? null : ctx.deviceId(), request);
    }

    /**
     * 变量 → metric：显式物模型短码（支持 component.variable 组合键）优先，内置表回落。
     *
     * @param variableName 变量名
     * @param productId    产品ID（可为 null）
     * @return 映射到的 metric；无法映射返回 null，绝不猜测
     */
    public String toMetric(String variableName, Long productId) {
        if (variableName == null || variableName.isBlank()) {
            return null;
        }
        Map<String, String> explicit = thingPointMapFacade.shortCodeMap(productId);
        String metric = explicit.get(variableName);
        if (metric != null && !metric.isBlank()) {
            return metric;
        }
        return BUILTIN_VARIABLES.get(variableName);
    }

    /** best-effort 读取旧值（2 秒超时）：读失败不阻断 Set，审计里标 unavailable。 */
    private Map<String, String> readOldValues(Long deviceId, ArrayNode setVariableData) {
        Map<String, String> old = new LinkedHashMap<>();
        ObjectNode request = objectMapper.createObjectNode();
        ArrayNode list = request.putArray("getVariableData");
        for (JsonNode item : setVariableData) {
            ObjectNode query = objectMapper.createObjectNode();
            query.set("component", item.path("component").deepCopy());
            query.set("variable", item.path("variable").deepCopy());
            copyText(item, query, "attributeType");
            list.add(query);
        }
        try {
            JsonNode response = remote.send(deviceId, "GetVariables", request, Duration.ofSeconds(2));
            JsonNode results = response.path("getVariableResult");
            if (results.isArray()) {
                for (JsonNode result : results) {
                    if (result.hasNonNull("attributeValue")) {
                        old.put(locationKey(result), result.get("attributeValue").asText());
                    }
                }
            }
        } catch (RuntimeException e) {
            log.debug("event=ocpp.variable.old_value.failed device={} cause={}",
                    deviceId, e.getClass().getSimpleName());
        }
        return old;
    }

    /** 审计只记脱敏后的值摘要，不记完整变量值（可能含站点/安全配置）。 */
    private void auditSet(Long deviceId, Map<String, String> oldValues,
                          Map<String, String> requested, JsonNode stationResults) {
        String operator = "unknown";
        try {
            if (StpUtil.isLogin()) {
                operator = String.valueOf(StpUtil.getLoginId());
            }
        } catch (RuntimeException ignored) {
            // 系统内部调用：保留 unknown
        }
        for (Map.Entry<String, String> entry : requested.entrySet()) {
            String key = entry.getKey();
            JsonNode status = findStatus(stationResults, key);
            String value = oldValues.getOrDefault(key, "unavailable");
            log.info("event=ocpp.variable.set device={} operator={} variable={} old={} new={} status={}",
                    deviceId, OcppLogSanitizer.excerpt(operator, 64),
                    OcppLogSanitizer.excerpt(key, 96),
                    OcppLogSanitizer.excerpt(value, 64),
                    OcppLogSanitizer.excerpt(entry.getValue(), 64),
                    OcppLogSanitizer.excerpt(status == null ? "unknown" : status.asText(), 32));
        }
    }

    /** 定位键：component.name/instance + variable.name/instance，大小写归一。 */
    private static String locationKey(JsonNode item) {
        String component = OcppRequestHandler.text(item.path("component"), "name");
        String componentInstance = OcppRequestHandler.text(item.path("component"), "instance");
        String variable = variableName(item);
        String variableInstance = OcppRequestHandler.text(item.path("variable"), "instance");
        return String.join("/", nullToEmpty(component), nullToEmpty(componentInstance),
                nullToEmpty(variable), nullToEmpty(variableInstance)).toLowerCase(Locale.ROOT);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String variableName(JsonNode item) {
        return OcppRequestHandler.text(item.path("variable"), "name");
    }

    private static JsonNode findStatus(JsonNode results, String key) {
        if (results == null || !results.isArray()) {
            return null;
        }
        for (JsonNode result : results) {
            if (key.equals(locationKey(result))) {
                return result.get("attributeStatus");
            }
        }
        return null;
    }

    /** 未知变量结果：保持原变量定位节点，状态固定 UnknownVariable。 */
    private ObjectNode unknownResult(JsonNode item) {
        ObjectNode result = objectMapper.createObjectNode();
        result.set("component", item.path("component").deepCopy());
        result.set("variable", item.path("variable").deepCopy());
        copyText(item, result, "attributeType");
        result.put("attributeStatus", UNKNOWN_VARIABLE);
        return result;
    }

    private JsonNode requireItems(JsonNode request, String field) {
        JsonNode items = request == null ? null : request.path(field);
        if (items == null || !items.isArray() || items.isEmpty()) {
            throw new BusinessException(400, field + " 必须是非空数组");
        }
        return items;
    }

    private static void copyText(JsonNode from, ObjectNode to, String field) {
        String value = OcppRequestHandler.text(from, field);
        if (value != null) {
            to.put(field, value);
        }
    }

    private Long productIdOf(Long deviceId) {
        if (deviceId == null) {
            return null;
        }
        DeviceInstance device = deviceInstanceService.getById(deviceId);
        return device == null ? null : device.getProductId();
    }
}
