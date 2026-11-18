package com.energy.common.observability.logdiag;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/** 日志诊断的只读 DTO（记录不携带请求体、响应体、header 或凭据）。 */
public final class LogDiagDto {

    private LogDiagDto() {}

    /** 一次诊断请求：所有可选项均为 null=不限制。 */
    public record Query(
            @Size(max = 256) String traceId,
            @Size(max = 256) String runId,
            @Size(max = 256) String task,
            @Size(max = 32) String level,
            @Size(max = 512) String contains,
            @Size(max = 64) String start,
            @Size(max = 64) String end,
            @Min(0) @Max(1000) int limit) {}

    /** 一条匹配日志；异常续行归属于该条记录，受独立的堆栈长度上限约束。 */
    public record Entry(String time, String level, String logger, String thread, String traceId,
                        String runId, String task, String tenantId, String userId,
                        String httpMethod, String path, String message, String sourceFile,
                        ExceptionDetail exception) {}

    /** 只在受保护的诊断结果中返回，不由站外摘要转发。 */
    public record ExceptionDetail(String type, String rootCauseType, String location,
                                  List<String> stackTrace, boolean truncated) {}

    /** 按 logger / 事件 / 消息模式聚合的计数。 */
    public record Counter(String key, int count, String sample) {}

    /** 根因线索（规则归纳，不做 LLM 推断/不外发原始日志）。 */
    public record Finding(String severity, String title, String evidence, String suggestion) {}

    /** 完整诊断结果。 */
    public record Result(String scanId, int filesScanned, long linesScanned, boolean truncated,
                         Map<String, Object> summary, List<Entry> entries,
                         List<Counter> topErrors, List<Finding> findings, List<String> warnings) {}
}
