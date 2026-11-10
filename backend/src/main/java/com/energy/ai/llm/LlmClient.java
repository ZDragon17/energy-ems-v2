package com.energy.ai.llm;

import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.annotation.Observed;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容 chat/completions 客户端（默认经本机 Magpie 网关）。
 *
 * <p>为什么不引 SDK：只需一个非流式调用，JDK HttpClient 足够，避免新增依赖与许可审查。
 * base-url 为空即视为未启用，调用方据 {@link #enabled()} 返回明确提示而不是报错。</p>
 */
@Slf4j
@Component
public class LlmClient {

    private final ObjectMapper objectMapper;
    private final HttpClient http;
    private final String baseUrl;
    private final String model;
    private final String apiKey;
    private final Duration timeout;

    @org.springframework.beans.factory.annotation.Autowired
    public LlmClient(ObjectMapper objectMapper,
                     @Value("${energy.ai.llm.base-url:}") String baseUrl,
                     @Value("${energy.ai.llm.model:group/deck-auto}") String model,
                     @Value("${energy.ai.llm.api-key:}") String apiKey,
                     @Value("${energy.ai.llm.timeout-seconds:60}") int timeoutSeconds) {
        this(objectMapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(),
                baseUrl, model, apiKey, Duration.ofSeconds(timeoutSeconds));
    }

    /** 测试注入用（http 可为 null，配合覆写 doSend） */
    LlmClient(ObjectMapper objectMapper, HttpClient http, String baseUrl, String model, String apiKey,
              Duration timeout) {
        this.objectMapper = objectMapper;
        this.http = http;
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.model = model;
        this.apiKey = apiKey;
        this.timeout = timeout;
    }

    public boolean enabled() {
        return !baseUrl.isBlank();
    }

    public String model() {
        return model;
    }

    /**
     * 单轮对话（OTel span 自动承载耗时与错误）。
     *
     * @throws BusinessException 503：网关不可达/非 2xx/返回体无内容
     */
    @Observed(name = "energy.ai.llm.chat")
    public String chat(String system, String user) {
        if (!enabled()) {
            throw new BusinessException(503, "大模型未启用（energy.ai.llm.base-url 未配置）");
        }
        try {
            String body = objectMapper.writeValueAsString(Map.of(
                    "model", model,
                    "temperature", 0.2,
                    "messages", List.of(
                            Map.of("role", "system", "content", system),
                            Map.of("role", "user", "content", user))));
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .timeout(timeout)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (apiKey != null && !apiKey.isBlank()) {
                req.header("Authorization", "Bearer " + apiKey);
            }
            HttpResponse<String> resp = doSend(req.build());
            if (resp.statusCode() / 100 != 2) {
                log.warn("大模型网关返回非 2xx: status={}, body={}", resp.statusCode(), abbreviate(resp.body()));
                throw new BusinessException(503, "大模型网关调用失败: HTTP " + resp.statusCode());
            }
            JsonNode content = objectMapper.readTree(resp.body()).path("choices").path(0).path("message")
                    .path("content");
            if (content.isMissingNode() || content.asText().isBlank()) {
                throw new BusinessException(503, "大模型返回为空");
            }
            return content.asText();
        } catch (BusinessException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(503, "大模型调用被中断");
        } catch (Exception e) {
            log.warn("大模型调用异常: {}", e.toString());
            throw new BusinessException(503, "大模型网关不可达: " + e.getClass().getSimpleName());
        }
    }

    /** 单测覆写点：不真发网络即可注入预置响应/异常 */
    HttpResponse<String> doSend(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String abbreviate(String s) {
        return s == null || s.length() <= 300 ? s : s.substring(0, 300) + "...";
    }
}
