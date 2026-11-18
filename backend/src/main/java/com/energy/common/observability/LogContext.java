package com.energy.common.observability;

import org.slf4j.MDC;

import java.util.Map;
import java.util.UUID;

/** 诊断上下文作用域：只传递 MDC，不传递 TenantContext 等权限状态。 */
public final class LogContext implements AutoCloseable {
    private final Map<String, String> previous;

    private LogContext(Map<String, String> context) {
        previous = MDC.getCopyOfContextMap();
        restore(context);
    }

    /** 后台任务的一轮执行；沿用已存在的观测 traceId，额外生成独立 runId。 */
    public static LogContext task(String task) {
        LogContext scope = new LogContext(MDC.getCopyOfContextMap());
        MDC.put("task", task);
        MDC.put("runId", UUID.randomUUID().toString().replace("-", ""));
        MDC.remove("tenantId");
        MDC.remove("userId");
        MDC.remove("httpMethod");
        MDC.remove("path");
        return scope;
    }

    /** 提交时捕获，请求外线程执行后还原线程原 MDC，异常路径也还原。 */
    public static Runnable wrap(Runnable work) {
        Map<String, String> captured = MDC.getCopyOfContextMap();
        return () -> {
            try (LogContext ignored = new LogContext(captured)) {
                work.run();
            }
        };
    }

    private static void restore(Map<String, String> context) {
        if (context == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(context);
        }
    }

    @Override
    public void close() {
        restore(previous);
    }
}
