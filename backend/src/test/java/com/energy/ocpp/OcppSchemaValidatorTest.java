package com.energy.ocpp;

import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 复审 M-08：真实 OCPP 2.0.1 Schema 校验单测（不 mock validator）。
 *
 * <p>直接 {@code new OcppSchemaValidator()} 并调用包级可见的 {@code loadSchemas()}，
 * 从 classpath 真实加载全部 128 个 schema 文件、按各自 {@code $id} 建立 URN → 内容
 * 映射并用 networknt draft-06 编译，校验合法/非法 payload 与 {@code $ref} 解析。
 * 全程不启动 Spring、不连 DB、不 mock 校验器——撤销真实加载/URN 注册/字段校验即测试红。</p>
 */
class OcppSchemaValidatorTest {

    private static final String URN_PREFIX = "urn:OCPP:Cp:2:2020:3:";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OcppSchemaValidator validator;

    @BeforeEach
    void setUp() throws Exception {
        validator = new OcppSchemaValidator();
        // loadSchemas() 包级可见：同包测试直接调用，走真实 PathMatchingResourcePatternResolver 加载
        validator.loadSchemas();
    }

    @Test
    @DisplayName("真实加载 128 个 schema，且按各文件 $id 建立 URN → 内容映射")
    void loadsAllRealSchemasAsUrns() {
        @SuppressWarnings("unchecked")
        Map<String, String> sources =
                (Map<String, String>) ReflectionTestUtils.getField(validator, "schemaSources");
        assertNotNull(sources);
        assertEquals(128, sources.size(), "必须真实加载全部 128 个 OCPP 2.0.1 schema 定义");
        assertTrue(sources.keySet().stream().allMatch(k -> k.startsWith(URN_PREFIX)),
                "schemaSources 的键必须是 OCPP URN（$id）");
        assertTrue(sources.containsKey(URN_PREFIX + "BootNotificationRequest"));
        assertTrue(sources.containsKey(URN_PREFIX + "HeartbeatRequest"));
        assertTrue(sources.containsKey(URN_PREFIX + "TransactionEventRequest"));
        // 内容必须是真实 schema 文件（含自身 $id URN），而非空占位
        String heartbeat = sources.get(URN_PREFIX + "HeartbeatRequest");
        assertNotNull(heartbeat);
        assertTrue(heartbeat.contains(URN_PREFIX + "HeartbeatRequest"),
                "schemaSources 必须保存真实 schema 内容供 $ref/URN 解析");
    }

    @Test
    @DisplayName("合法 BootNotification / Heartbeat payload 通过真实 schema 校验")
    void validPayloadsPass() {
        assertDoesNotThrow(() -> validator.validateRequest("Heartbeat", MAPPER.readTree("{}")));
        assertDoesNotThrow(() -> validator.validateRequest("Heartbeat",
                MAPPER.readTree("{\"customData\":{\"vendorId\":\"ACME\"}}")));
        assertDoesNotThrow(() -> validator.validateRequest("BootNotification", MAPPER.readTree("""
                {"reason":"PowerUp","chargingStation":{"model":"M","vendorName":"V","serialNumber":"SN-1"}}
                """)));
    }

    @Test
    @DisplayName("非法字段：多余字段 / 类型错误 / 缺 required / 枚举外值 → BusinessException(400)")
    void invalidPayloadsRejectedWith400() throws JsonProcessingException {
        // 多余字段（additionalProperties=false）
        assertBusiness400("Heartbeat", MAPPER.readTree("{\"unexpected\":1}"));
        // 类型错误（reason 应为枚举字符串）
        assertBusiness400("BootNotification", MAPPER.readTree("""
                {"reason":123,"chargingStation":{"model":"M","vendorName":"V"}}
                """));
        // 缺顶层 required（reason）
        assertBusiness400("BootNotification", MAPPER.readTree("""
                {"chargingStation":{"model":"M","vendorName":"V"}}
                """));
        // 缺嵌套 required（chargingStation.model / vendorName）
        assertBusiness400("BootNotification", MAPPER.readTree("""
                {"reason":"PowerUp","chargingStation":{}}
                """));
        // 枚举外取值
        assertBusiness400("BootNotification", MAPPER.readTree("""
                {"reason":"NotARealReason","chargingStation":{"model":"M","vendorName":"V"}}
                """));
    }

    @Test
    @DisplayName("未知 Action 不在 schema 中 → BusinessException(400)（fail-closed）")
    void unknownActionRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> validator.validateRequest("NoSuchAction", MAPPER.createObjectNode()));
        assertEquals(400, ex.getCode());
    }

    @Test
    @DisplayName("$ref 解析：TransactionEventRequest 的 #/definitions/TransactionType 内部引用真实生效")
    void internalRefResolves() throws JsonProcessingException {
        // transactionInfo 为 #/definitions/TransactionType 的 $ref（required=transactionId、additionalProperties=false）
        // 合法：引用目标被解析后放行
        assertDoesNotThrow(() -> validator.validateRequest("TransactionEvent", MAPPER.readTree("""
                {"eventType":"Started","timestamp":"2026-11-26T10:00:00Z",
                 "triggerReason":"Authorized","seqNo":1,
                 "transactionInfo":{"transactionId":"tx-1"}}
                """)));
        // 引用目标内多余字段：只有 $ref 真正被解析并强制 additionalProperties=false 才会拒绝
        assertBusiness400("TransactionEvent", MAPPER.readTree("""
                {"eventType":"Started","timestamp":"2026-11-26T10:00:00Z",
                 "triggerReason":"Authorized","seqNo":1,
                 "transactionInfo":{"transactionId":"tx-1","unexpectedExtra":1}}
                """));
        // 引用目标内缺 required：证明 $ref 的 required=transactionId 生效
        assertBusiness400("TransactionEvent", MAPPER.readTree("""
                {"eventType":"Started","timestamp":"2026-11-26T10:00:00Z",
                 "triggerReason":"Authorized","seqNo":1,
                 "transactionInfo":{}}
                """));
    }

    private void assertBusiness400(String action, JsonNode payload) {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> validator.validateRequest(action, payload));
        assertEquals(400, ex.getCode(), action + " 非法 payload 应以 400 拒绝");
    }
}
