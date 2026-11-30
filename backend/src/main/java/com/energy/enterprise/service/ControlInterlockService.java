package com.energy.enterprise.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.device.service.CommandGuard;
import com.energy.enterprise.engine.InterlockEngine;
import com.energy.enterprise.entity.DomainObject;
import com.energy.enterprise.mapper.DomainObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 控制联锁服务：把领域模型里的联锁条件用于命令下发前的门禁。
 *
 * <p>联锁条件存为 domain_object（domain=control, objectType=interlock），
 * 属性含 field/operator/expected/action。设备能力上下文存为 domain_object
 * （domain=control, objectType=device_capability），属性含 deviceId，
 * 其余键作为该设备的联锁上下文值。</p>
 */
@Service
@RequiredArgsConstructor
public class ControlInterlockService implements CommandGuard {

    private final DomainObjectMapper objectMapper;
    private final DomainCapabilitySupport support;
    private final ObjectMapper objectMapperJson;

    /** 加载站点的全部生效联锁条件。 */
    public List<InterlockEngine.Condition> loadConditions(Long siteId) {
        List<DomainObject> objects = objectMapper.selectList(new LambdaQueryWrapper<DomainObject>()
                .eq(DomainObject::getSiteId, siteId)
                .eq(DomainObject::getDomain, "control")
                .eq(DomainObject::getObjectType, "interlock")
                .eq(DomainObject::getStatus, "active")
                .orderByAsc(DomainObject::getId));
        List<InterlockEngine.Condition> conditions = new ArrayList<>(objects.size());
        for (DomainObject object : objects) {
            Map<String, Object> attributes = readAttributes(object.getAttributes());
            String field = str(attributes.get("field"));
            String operator = str(attributes.get("operator"));
            String expected = str(attributes.get("expected"));
            if (field == null || operator == null || expected == null) {
                continue;
            }
            boolean blocking = !"allow".equals(str(attributes.get("action")));
            conditions.add(new InterlockEngine.Condition(object.getCode(), field, operator,
                    expected, blocking));
        }
        return conditions;
    }

    /** 装载设备联锁上下文：设备基础字段 + 设备能力对象的属性。 */
    public Map<String, Object> buildContext(Long siteId, Long deviceId, Map<String, Object> base) {
        Map<String, Object> context = new HashMap<>();
        if (base != null) {
            context.putAll(base);
        }
        List<DomainObject> capabilities = objectMapper.selectList(new LambdaQueryWrapper<DomainObject>()
                .eq(DomainObject::getSiteId, siteId)
                .eq(DomainObject::getDomain, "control")
                .eq(DomainObject::getObjectType, "device_capability")
                .eq(DomainObject::getStatus, "active"));
        for (DomainObject capability : capabilities) {
            Map<String, Object> attributes = readAttributes(capability.getAttributes());
            Object capabilityDevice = attributes.remove("deviceId");
            if (capabilityDevice == null || !matchesDevice(capabilityDevice, deviceId)) {
                continue;
            }
            context.putAll(attributes);
        }
        return context;
    }

    /** 判定联锁（不抛异常）。 */
    public InterlockEngine.InterlockResult check(Long siteId, Map<String, Object> context) {
        support.requireSiteOwned(siteId);
        return InterlockEngine.evaluate(loadConditions(siteId), context);
    }

    /** 命令下发前的门禁：任一阻断性条件不满足即拒绝。 */
    public void requireAllowed(Long siteId, Map<String, Object> context) {
        InterlockEngine.InterlockResult result = check(siteId, context);
        if (!result.allowed()) {
            throw new BusinessException(409, "安全联锁不满足，禁止下发: "
                    + String.join(", ", result.blockedBy()));
        }
    }

    /** 命令下发守卫（device 域 SPI 实现）。 */
    @Override
    public void requireAllowed(Long siteId, Long deviceId, Map<String, Object> context) {
        // 无租户上下文（如定时任务、内部服务直调）没有租户作用域可判定，
        // 此时行级过滤也会旁路，查询到的条件不具备归属意义，直接跳过联锁判定。
        if (siteId == null || siteId == 0L || TenantContext.getTenantId() == null) {
            return;
        }
        support.requireSiteOwned(siteId);
        Map<String, Object> merged = buildContext(siteId, deviceId, context);
        InterlockEngine.InterlockResult result =
                InterlockEngine.evaluate(loadConditions(siteId), merged);
        if (!result.allowed()) {
            throw new BusinessException(409, "安全联锁不满足，禁止下发: "
                    + String.join(", ", result.blockedBy()));
        }
    }

    private static boolean matchesDevice(Object capabilityDevice, Long deviceId) {
        if (deviceId == null) {
            return false;
        }
        try {
            BigDecimal value = new BigDecimal(String.valueOf(capabilityDevice));
            return value.compareTo(new BigDecimal(deviceId)) == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private Map<String, Object> readAttributes(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapperJson.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
