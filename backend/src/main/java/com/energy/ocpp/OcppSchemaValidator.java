package com.energy.ocpp;

import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * OCPP 2.0.1 官方 JSON Schema 校验（draft-06）。
 *
 * <p>schema 文件原样取自 OCA 发布包（128 个 Request/Response + DataTypes），
 * 放在 classpath {@code ocpp/schemas/2.0.1/}。按各文件自身的 {@code $id}
 * 建立 URN → 内容映射，使 {@code $ref} 能在 jar 内解析——不在 Java 里
 * 手写消息字段，规范更新时只需替换资源文件。</p>
 */
@Slf4j
@Component
public class OcppSchemaValidator {

    private static final String SCHEMA_PATTERN = "classpath*:ocpp/schemas/2.0.1/*.json";
    /** OCPP 2.0.1 FINAL schema 的 URN 前缀（ddosoft/OCA 发布包原样） */
    private static final String URN_PREFIX = "urn:OCPP:Cp:2:2020:3:";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Map<String, String> schemaSources = new HashMap<>();
    private final Map<String, JsonSchema> compiled = new ConcurrentHashMap<>();
    private JsonSchemaFactory factory;

    @PostConstruct
    void loadSchemas() throws Exception {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        for (Resource resource : resolver.getResources(SCHEMA_PATTERN)) {
            try (InputStream in = resource.getInputStream()) {
                byte[] bytes = in.readAllBytes();
                JsonNode node = objectMapper.readTree(bytes);
                String id = node.path("$id").asText(null);
                if (id != null && !id.isBlank()) {
                    schemaSources.put(id, new String(bytes, StandardCharsets.UTF_8));
                }
            }
        }
        if (schemaSources.isEmpty()) {
            throw new IllegalStateException("未加载到 OCPP 2.0.1 schema 资源——拒绝启动（无协议校验的 CSMS 不可上线）");
        }
        JsonSchemaFactory base = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V6);
        factory = JsonSchemaFactory.builder(base)
                .schemaLoaders(loaders -> loaders.schemas(urn -> schemaSources.get(urn)))
                .build();
        log.info("OCPP 2.0.1 schemas loaded: {} definitions", schemaSources.size());
    }

    /**
     * 校验充电站发来的 Request payload；schema 缺失或字段不合规均 fail-closed。
     *
     * @param action  OCPP Action 名（如 BootNotification）
     * @param payload CALL 帧的第 4 元素
     */
    public void validateRequest(String action, JsonNode payload) {
        if (action == null || action.isBlank() || payload == null) {
            throw new BusinessException(400, "OCPP 帧缺少 action/payload");
        }
        String urn = URN_PREFIX + action + "Request";
        JsonSchema schema = compiled.computeIfAbsent(urn, key -> {
            if (!schemaSources.containsKey(key)) {
                throw new BusinessException(400, "OCPP Action 不在 2.0.1 schema 中: " + action);
            }
            return factory.getSchema(SchemaLocation.of(key));
        });
        Set<ValidationMessage> errors = schema.validate(payload);
        if (!errors.isEmpty()) {
            String detail = errors.stream().limit(3).map(ValidationMessage::getMessage)
                    .reduce((a, b) -> a + "; " + b).orElse("");
            throw new BusinessException(400, "OCPP " + action + " 字段不合规: " + detail);
        }
    }
}
