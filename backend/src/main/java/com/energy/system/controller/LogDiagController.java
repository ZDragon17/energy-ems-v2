package com.energy.system.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.energy.common.exception.BusinessException;
import com.energy.common.observability.logdiag.LogDiagDto;
import com.energy.common.observability.logdiag.LogDiagEgress;
import com.energy.common.observability.logdiag.LogDiagService;
import com.energy.common.result.Result;
import com.energy.system.aop.OpLog;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 日志诊断与出口接口（只读；仅超级管理员）。
 *
 * <p>MCP 风格工具描述由 {@code GET /tools} 暴露：外部 agent 可读描述后调用
 * {@code POST /diagnose} 与 {@code POST /egress/send}，无需引入 MCP SDK。
 * 原始日志不出网，出口仅推送压缩摘要；{@code POST /diagnose} 与 {@code POST /egress/send}
 * 经 {@code @OpLog} 记操作日志，{@code GET /tools}、{@code GET /egresses} 只读发现不审计。</p>
 */
@RestController
@RequestMapping("/api/system/logdiag")
@SaCheckRole(value = {"SUPER_ADMIN"}, mode = SaMode.OR)
public class LogDiagController {

    private final LogDiagService service;
    private final List<LogDiagEgress> egresses;

    public LogDiagController(LogDiagService service, List<LogDiagEgress> egresses) {
        this.service = service;
        this.egresses = egresses;
    }

    /** MCP 风格工具清单（外部 agent 可发现能力与字段）。 */
    @GetMapping("/tools")
    public Result<Map<String, Object>> tools() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tools", List.of(
                tool("logdiag.diagnose", "只读扫描运行日志，按 traceId/runId/task/级别/关键词过滤并给出根因线索",
                        querySchema(), "返回 entries/topErrors/findings；不含请求 body/header/cookie"),
                tool("logdiag.egress.send", "按 query 重新诊断，仅把服务端生成的摘要推送到企业微信或接收同格式的通用 webhook",
                        Map.of("type", "object", "properties", Map.of(
                                        "egress", optionalStringSchema(64), "title", optionalStringSchema(80),
                                        "query", querySchema()),
                                "required", List.of("query"), "additionalProperties", false),
                        "不接受自由文本透传；出口默认禁用，目标需通过 SSRF 校验")));
        out.put("describe", service.describe());
        return Result.success(out);
    }

    /** 日志诊断（只读）。 */
    @OpLog(module = "日志诊断", action = "查询日志诊断")
    @PostMapping("/diagnose")
    public Result<LogDiagDto.Result> diagnose(@Valid @NotNull @RequestBody LogDiagDto.Query query) {
        return Result.success(service.diagnose(query));
    }

    /** 手动发送诊断摘要到出口（企业微信/通用 webhook）。 */
    @OpLog(module = "日志诊断", action = "推送诊断摘要")
    @PostMapping("/egress/send")
    public Result<Map<String, Object>> send(@Valid @NotNull @RequestBody EgressRequest req) {
        if (req == null || req.query() == null) {
            throw new BusinessException(400, "query 不能为空（仅接受服务端按日志生成的摘要出站）");
        }
        LogDiagEgress egress = egresses.stream()
                .filter(e -> req.egress() == null || req.egress().isBlank() || e.name().equals(req.egress()))
                .findFirst().orElseThrow(() -> new BusinessException(400, "出口不存在"));
        if (!egress.enabled()) throw new BusinessException(503, "出口未配置或未启用");
        LogDiagDto.Query query = req.query();
        String title = sanitizeTitle(req.title());
        String summary = service.renderSummary(service.diagnose(query));
        return Result.success(egress.send(title, summary));
    }

    /** 列出出口状态（不回显密钥）。 */
    @GetMapping("/egresses")
    public Result<List<Map<String, Object>>> egresses() {
        return Result.success(egresses.stream().map(e -> Map.<String, Object>of("name", e.name(), "enabled", e.enabled())).toList());
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> inputSchema, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("description", description);
        m.put("inputSchema", inputSchema);
        m.put("note", note);
        return m;
    }

    private static Map<String, Object> querySchema() {
        return Map.of("type", "object", "properties", Map.of(
                        "traceId", optionalStringSchema(256), "runId", optionalStringSchema(256),
                        "task", optionalStringSchema(256), "level", optionalStringSchema(32),
                        "contains", optionalStringSchema(512),
                        "start", Map.of("type", List.of("string", "null"), "maxLength", 64,
                                "description", "带时区的 ISO-8601 时间；null 或空白表示不限"),
                        "end", Map.of("type", List.of("string", "null"), "maxLength", 64,
                                "description", "带时区的 ISO-8601 时间；null 或空白表示不限"),
                        "limit", Map.of("type", "integer", "minimum", 0, "maximum", 1000,
                                "default", 0, "description", "0 使用服务端配置上限；正数仍受服务端上限约束")),
                "additionalProperties", false);
    }

    private static Map<String, Object> optionalStringSchema(int maxLength) {
        return Map.of("type", List.of("string", "null"), "maxLength", maxLength);
    }

    /** 标题只允许不包含控制字符的短文本，防 webhook 消息格式注入。 */
    private static String sanitizeTitle(String raw) {
        if (raw == null || raw.isBlank()) return "日志诊断";
        String cleaned = raw.trim().replaceAll("[\\r\\n\\t|]", " ").replaceAll("[\\p{Cntrl}]", "").trim();
        if (cleaned.isBlank()) return "日志诊断";
        return cleaned.codePointCount(0, cleaned.length()) > 80
                ? cleaned.substring(0, cleaned.offsetByCodePoints(0, 80)) : cleaned;
    }

    /** 出口发送请求：仅允许传诊断条件，摘要在服务端生成（防 webhook 被滥用为任意消息中继）。 */
    public record EgressRequest(
            @Size(max = 64) String egress,
            @Size(max = 80) String title,
            @Valid @NotNull LogDiagDto.Query query) {}
}
