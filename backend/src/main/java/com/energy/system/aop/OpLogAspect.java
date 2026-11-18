package com.energy.system.aop;

import cn.dev33.satoken.stp.StpUtil;
import com.energy.common.context.TenantContext;
import com.energy.system.entity.SysOperationLog;
import com.energy.system.entity.SysUser;
import com.energy.system.mapper.SysUserMapper;
import com.energy.system.service.ISysOperationLogService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import com.energy.common.observability.LogContext;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.Locale;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 操作日志切面：拦截 @OpLog 标注的方法，落库 sys_operation_log。
 *
 * <p>入参中的 password/oldPassword/newPassword 字段会脱敏为 ******；
 * 无论目标方法成功或抛异常，都会记录（异常重新抛出）。
 * 实体组装（StpUtil/IP 等请求上下文）在请求线程内完成，仅落库一步异步——
 * 同步 DB 写在响应路径上曾是登录接口的主要耗时（性能实测 P95 贴线根因）。</p>
 */
@Slf4j
@Aspect
@Component
public class OpLogAspect {

    /** 入参快照最大长度 */
    private static final int MAX_PARAMS_LENGTH = 2000;

    /** 需要脱敏的字段名（code：激活码等一次性凭证；secret：webhook 密钥——均不应明文入审计日志） */
    private static final Set<String> SENSITIVE_KEYS = Set.of("password", "oldpassword", "newpassword",
            "code", "secret", "token", "accesstoken", "refreshtoken", "authorization", "apikey",
            "clientsecret", "credential");

    private final ISysOperationLogService operationLogService;
    private final SysUserMapper userMapper;
    private final ObjectMapper objectMapper;

    /** 有界队列，满时拒绝新记录并明确报警，业务线程不等待数据库。 */
    private final ThreadPoolExecutor logExecutor;
    private final AtomicLong dropped = new AtomicLong();

    /**
     * 构造注入日志服务、用户 Mapper 与 Jackson。
     *
     * @param operationLogService 操作日志服务
     * @param userMapper          用户 Mapper
     * @param objectMapper        Jackson
     */
    @Autowired
    public OpLogAspect(ISysOperationLogService operationLogService,
                      SysUserMapper userMapper,
                      ObjectMapper objectMapper) {
        this(operationLogService, userMapper, objectMapper, 1000);
    }

    OpLogAspect(ISysOperationLogService operationLogService, SysUserMapper userMapper,
                ObjectMapper objectMapper, int capacity) {
        this.operationLogService = operationLogService;
        this.userMapper = userMapper;
        this.objectMapper = objectMapper;
        this.logExecutor = new ThreadPoolExecutor(1, 1, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(capacity), r -> {
                    Thread thread = new Thread(r, "op-log-writer");
                    thread.setDaemon(true);
                    return thread;
                }, (task, executor) -> {
                    long count = dropped.incrementAndGet();
                    log.error("event=audit.write.dropped reason={} droppedTotal={} queueSize={}",
                            executor.isShutdown() ? "shutdown" : "queue-full", count, executor.getQueue().size());
                });
    }

    /** 正常关闭有限等待；SIGKILL 无法执行回调，未写入记录仍可能丢失。 */
    @PreDestroy
    public void close() {
        logExecutor.shutdown();
        try {
            if (!logExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                int pending = logExecutor.shutdownNow().size();
                log.error("event=audit.shutdown.timeout pending={} droppedTotal={}", pending, dropped.addAndGet(pending));
            }
        } catch (InterruptedException e) {
            int pending = logExecutor.shutdownNow().size();
            log.error("event=audit.shutdown.interrupted pending={} droppedTotal={}", pending, dropped.addAndGet(pending));
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 环绕拦截 @OpLog 方法。
     *
     * @param joinPoint 连接点
     * @param opLog     注解
     * @return 目标方法返回值
     * @throws Throwable 目标方法异常
     */
    @Around("@annotation(opLog)")
    public Object around(ProceedingJoinPoint joinPoint, OpLog opLog) throws Throwable {
        return audit(joinPoint, opLog.module(), opLog.action());
    }

    /**
     * 默认审计：@RestController 里所有写方法（POST/PUT/DELETE/PATCH），未标 @OpLog 也未 @NoAudit 豁免的，
     * 模块与动作取 Javadoc 首句，缺失时退化为"请求方法 + 路径模式"。
     *
     * @param joinPoint 连接点
     * @return 目标方法返回值
     * @throws Throwable 目标方法异常
     */
    @Around("@within(org.springframework.web.bind.annotation.RestController)"
            + " && (@annotation(org.springframework.web.bind.annotation.PostMapping)"
            + " || @annotation(org.springframework.web.bind.annotation.PutMapping)"
            + " || @annotation(org.springframework.web.bind.annotation.DeleteMapping)"
            + " || @annotation(org.springframework.web.bind.annotation.PatchMapping))"
            + " && !@annotation(com.energy.system.aop.OpLog)"
            + " && !@annotation(com.energy.system.aop.NoAudit)")
    public Object aroundDefaultWrite(ProceedingJoinPoint joinPoint) throws Throwable {
        return audit(joinPoint, null, null);
    }

    private Object audit(ProceedingJoinPoint joinPoint, String module, String action) throws Throwable {
        long start = System.currentTimeMillis();
        Object result = null;
        Throwable error = null;
        try {
            result = joinPoint.proceed();
            return result;
        } catch (Throwable t) {
            error = t;
            throw t;
        } finally {
            try {
                SysOperationLog entity = buildLog(joinPoint, module, action, System.currentTimeMillis() - start, error);
                logExecutor.execute(LogContext.wrap(() -> {
                    try {
                        if (!operationLogService.save(entity)) {
                            log.error("event=audit.write.failed reason=save-returned-false module={} action={} method={}",
                                    entity.getModule(), entity.getAction(), entity.getMethod());
                        }
                    } catch (Exception e) {
                        log.error("event=audit.write.failed module={} action={} method={}",
                                entity.getModule(), entity.getAction(), entity.getMethod(), e);
                    }
                }));
            } catch (Exception e) {
                // 组装失败不能影响主流程
                log.error("event=audit.build.failed", e);
            }
        }
    }

    /**
     * 在请求线程内组装日志实体（依赖 Sa-Token 与 RequestContextHolder 上下文）。
     *
     * @param joinPoint 连接点
     * @param module    模块（null 时按 Javadoc / 类名推断）
     * @param action    动作（null 时按 Javadoc / 请求方法 + 路径推断）
     * @param costMs    耗时
     * @param error     目标方法抛出的异常（可能为 null）
     * @return 已填好的日志实体（尚未落库）
     */
    private SysOperationLog buildLog(ProceedingJoinPoint joinPoint, String module, String action, long costMs, Throwable error) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        SysOperationLog entity = new SysOperationLog();
        entity.setTenantId(TenantContext.getTenantId() == null ? 1L : TenantContext.getTenantId());
        entity.setModule(module != null ? module : defaultModule(signature));
        String resolvedAction = action != null ? action : defaultAction(signature);
        entity.setAction(resolvedAction + (error == null ? "" : "（失败）"));
        entity.setMethod(signature.getDeclaringType().getName() + "." + signature.getName());
        entity.setParams(safeParams(joinPoint.getArgs()));
        entity.setIp(resolveIp());
        entity.setCostMs(costMs);

        Object loginId = StpUtil.getLoginIdDefaultNull();
        if (loginId != null) {
            try {
                Long uid = Long.valueOf(String.valueOf(loginId));
                entity.setUserId(uid);
                SysUser user = userMapper.selectById(uid);
                if (user != null) {
                    entity.setUsername(user.getUsername());
                }
            } catch (NumberFormatException ignore) {
                // loginId 非数字时仅记录动作，不落用户
            }
        }
        return entity;
    }

    private static String defaultModule(MethodSignature signature) {
        Class<?> type = signature.getDeclaringType();
        String summary = OpenApiJavadocCustomizer.classSummary(type);
        return summary.isEmpty() ? type.getSimpleName().replaceFirst("Controller$", "") : summary;
    }

    private static String defaultAction(MethodSignature signature) {
        String summary = OpenApiJavadocCustomizer.methodSummary(signature.getMethod());
        if (!summary.isEmpty()) {
            return summary;
        }
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest request = attrs.getRequest();
            Object pattern = request.getAttribute(
                    org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            return request.getMethod() + " " + (pattern != null ? pattern : request.getRequestURI());
        }
        return signature.getName();
    }

    /**
     * 序列化入参并做敏感字段脱敏。
     *
     * @param args 入参数组
     * @return JSON 字符串（超长截断）
     */
    private String safeParams(Object[] args) {
        try {
            // 参数数组包成 List 逐项处理：可序列化的 POJO 正常脱敏输出，
            // 仅 HttpServletRequest/BindingResult 等不可序列化项标记 [skipped]——
            // 修复"数组入口落入 POJO 分支 convertValue 失败 → 整段 [unserializable params]/[skipped]"
            Object masked = maskArgs(java.util.Arrays.asList(args));
            String json = objectMapper.writeValueAsString(masked);
            if (json.length() > MAX_PARAMS_LENGTH) {
                json = json.substring(0, MAX_PARAMS_LENGTH);
            }
            return json;
        } catch (Exception e) {
            return "[unserializable params]";
        }
    }

    /**
     * 递归脱敏：Map 中敏感键的值替换为 ******。
     *
     * @param value 入参对象
     * @return 脱敏后的对象（原样或拷贝）
     */
    @SuppressWarnings("unchecked")
    private Object maskArgs(Object value) {
        if (value instanceof Map<?, ?> map) {
            java.util.Map<String, Object> copy = new java.util.HashMap<>();
            map.forEach((k, v) -> {
                String key = String.valueOf(k);
                if (SENSITIVE_KEYS.contains(key.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT))) {
                    copy.put(key, "******");
                } else {
                    copy.put(key, maskArgs(v));
                }
            });
            return copy;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(this::maskArgs).toList();
        }
        if (value instanceof String || value instanceof Number || value instanceof Boolean || value == null) {
            return value;
        }
        // POJO：先转成 Map 再脱敏，避免直接序列化 HttpServletRequest 等
        try {
            return maskArgs(objectMapper.convertValue(value, Map.class));
        } catch (Exception e) {
            // 不可序列化的非业务参数（HttpServletRequest/BindingResult/MultipartFile 等）跳过，
            // 不影响其余参数的审计——修复"含 request 参数的方法整段回退 [unserializable params]"
            return "[skipped]";
        }
    }

    /**
     * 解析客户端真实 IP（优先 X-Forwarded-For）。
     *
     * @return IP 字符串
     */
    private String resolveIp() {
        ServletRequestAttributes attrs = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return null;
        }
        HttpServletRequest request = attrs.getRequest();
        String xff = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(xff)) {
            int comma = xff.indexOf(',');
            return comma > 0 ? xff.substring(0, comma).trim() : xff.trim();
        }
        return request.getRemoteAddr();
    }
}
