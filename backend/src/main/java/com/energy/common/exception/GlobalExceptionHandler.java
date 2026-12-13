package com.energy.common.exception;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.exception.NotPermissionException;
import cn.dev33.satoken.exception.NotRoleException;
import com.energy.common.result.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 全局异常处理器：把异常统一转成 Result。
 *
 * <p>日志口径：稳定事件名（event=…）+ 原因码，不记请求体/请求头；预期 4xx 业务拒绝
 * WARN 不带栈；服务器侧故障（未知异常、Redis 依赖、code≥500 业务异常、已提交后的
 * 真实异常）ERROR 带全栈；纯客户端断连 WARN 不带栈。对外文案与 Result 结构不变。</p>
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 业务异常。
     *
     * @param e 业务异常
     * @return 失败结果
     */
    @ExceptionHandler(BusinessException.class)
    public Result<Void> handleBusiness(BusinessException e) {
        if (e.getCode() >= 500) {
            // 服务器侧业务故障（解析/序列化失败等显式 500）：ERROR 带全栈；对外文案不变
            log.error("event=req.business.failed code={} reason={}", e.getCode(), e.getMessage(), e);
        } else {
            // 预期业务拒绝（4xx）：WARN 不带栈，稳定事件名 + 原因码，不记请求体
            log.warn("event=req.business.rejected code={} reason={}", e.getCode(), e.getMessage());
        }
        // 复审 SEC-04：code>=500 的显式业务异常不回透内部 message（可能含序列化细节），
        // 与兜底 Exception 分支同口径；真实原因已在上方日志
        if (e.getCode() >= 500) {
            return Result.fail(e.getCode(), "系统内部错误");
        }
        return Result.fail(e.getCode(), e.getMessage());
    }

    /**
     * 未登录。
     *
     * @param e 未登录异常
     * @return 401
     */
    @ExceptionHandler(NotLoginException.class)
    public Result<Void> handleNotLogin(NotLoginException e) {
        return Result.fail(401, "未登录或登录已过期");
    }

    /**
     * 无权限。
     *
     * @param e 无权限异常
     * @return 403
     */
    @ExceptionHandler(NotPermissionException.class)
    public Result<Void> handleNoPerm(NotPermissionException e) {
        // 统一文案不回透权限码（内部命名枚举不外泄）；具体缺什么权限看日志
        log.warn("permission denied: {}", e.getPermission());
        return Result.fail(403, "无权限");
    }

    /**
     * 站点越权（TenantContext.assertSiteVisible 抛出）。
     *
     * @param e 安全异常
     * @return 403
     */
    @ExceptionHandler(SecurityException.class)
    public Result<Void> handleSiteForbidden(SecurityException e) {
        log.warn("site access denied: {}", e.getMessage());
        return Result.fail(403, e.getMessage());
    }

    /**
     * 角色不足（@SaCheckRole 校验失败）。
     *
     * @param e 角色异常
     * @return 403
     */
    @ExceptionHandler(NotRoleException.class)
    public Result<Void> handleNoRole(NotRoleException e) {
        return Result.fail(403, "无所需角色");
    }

    /**
     * 参数校验失败。
     *
     * @param e 校验异常
     * @return 400
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result<Void> handleValid(MethodArgumentNotValidException e) {
        FieldError fe = e.getBindingResult().getFieldError();
        String msg = fe == null ? "参数校验失败" : fe.getDefaultMessage();
        return Result.fail(400, msg);
    }

    /**
     * 表单绑定失败。
     *
     * @param e 绑定异常
     * @return 400
     */
    @ExceptionHandler(BindException.class)
    public Result<Void> handleBind(BindException e) {
        FieldError fe = e.getBindingResult().getFieldError();
        return Result.fail(400, fe == null ? "参数绑定失败" : fe.getDefaultMessage());
    }

    /**
     * 参数类型不匹配（如 ?days=abc）。
     *
     * @param e 类型不匹配异常
     * @return 400
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Result<Void> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return Result.fail(400, "参数类型错误: " + e.getName() + " 应为 "
                + (e.getRequiredType() == null ? "指定类型" : e.getRequiredType().getSimpleName()));
    }

    /**
     * 缺少必填请求参数。
     *
     * @param e 缺参异常
     * @return 400
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public Result<Void> handleMissingParam(MissingServletRequestParameterException e) {
        return Result.fail(400, "缺少必填参数: " + e.getParameterName());
    }

    /**
     * 请求体不可读（JSON 格式错误 / 类型不符）。
     *
     * @param e 消息不可读异常
     * @return 400
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<Void> handleUnreadable(HttpMessageNotReadableException e) {
        String reason = rootReason(e);
        // 根因只进日志，不回吐给调用方：内部类名与解析细节对客户端无价值，
        // 且会泄露实现结构；可定位性由日志承担。
        log.warn("event=req.body.unreadable reason={}", reason, e);
        return Result.fail(400, "请求体格式错误（JSON 解析失败）");
    }

    /**
     * 提取请求体解析失败的最内层原因。
     *
     * <p>此前该分支直接吞掉 cause，生产上「JSON 解析失败」无法定位到具体字段
     * （类型不符 / 日期格式 / 枚举非法等），只能靠猜。这里取最内层异常消息并截断，
     * 便于接口返回与日志都能直接看出问题点。</p>
     */
    private String rootReason(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        if (message == null || message.isBlank()) {
            return current.getClass().getSimpleName();
        }
        String single = message.replaceAll("\\s+", " ").trim();
        return single.length() <= 160 ? single : single.substring(0, 160);
    }

    /**
     * 未匹配任何端点的 /api 路径（此前落入兜底 500，日志 error 级噪音且语义误导）。
     *
     * @param e 静态资源未找到异常
     * @return 404
     */
    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public Result<Void> handleNoResource(org.springframework.web.servlet.resource.NoResourceFoundException e) {
        return Result.fail(404, "接口不存在");
    }

    /**
     * 路径匹配但 HTTP 方法不支持（如 GET 打到 PUT /{id} 模式上）。
     *
     * <p>此前落入兜底 500：GET /api/sites/205 会匹配 PUT /{id} 的路径模式，
     * GET 请求被判方法不支持后返回「系统内部错误」，语义误导且前端无法针对性提示。</p>
     *
     * @param e 方法不支持异常
     * @return 405
     */
    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    public Result<Void> handleMethodNotSupported(org.springframework.web.HttpRequestMethodNotSupportedException e) {
        return Result.fail(405, "请求方法不支持: " + e.getMessage());
    }

    /**
     * 方法参数级校验失败（@Validated 约束，如 @RequestParam 上的注解）。
     *
     * @param e 约束违反异常
     * @return 400
     */
    @ExceptionHandler(jakarta.validation.ConstraintViolationException.class)
    public Result<Void> handleConstraintViolation(jakarta.validation.ConstraintViolationException e) {
        return Result.fail(400, "参数校验失败: " + e.getMessage());
    }

    /**
     * 兜底未知异常。
     *
     * <p>纯客户端断连（SSE 长连接客户端中途退出是常态）时响应可能已提交/不可写——
     * 此时任何 Result 写入都会再抛 HttpMessageNotWritableException，噪音翻倍；
     * 检测到即降级为 warn（不带栈）并返回 null（Spring 跳过写入）。已提交 + 真实异常
     * 则 ERROR 带全栈留证后同样返回 null（正文已发出，无法再写错误信封）。</p>
     *
     * @param e        未知异常
     * @param response 当前响应（判断提交状态）
     * @return 500；断连/已提交时为 null；Redis 依赖故障为 503
     */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleOther(Exception e, HttpServletResponse response) {
        // 纯客户端断连（无论响应是否已提交）：常态噪音，WARN 不带栈
        if (isClientAbort(e)) {
            log.warn("event=req.client.aborted reason={}", rootMessage(e));
            return null;
        }
        // 响应已提交 + 真实异常：正文已发出、Result 写入只会二次抛错——ERROR 全栈留证后跳过写入
        if (response.isCommitted()) {
            log.error("event=req.error.after.commit httpStatus={}", response.getStatus(), e);
            return null;
        }
        // Redis 故障特判（R29 实测）：Sa-Token 会话存 Redis，Redis 停服时带会话校验的请求
        // 全部失败——返回 503 + 明确语义（依赖暂不可用），而非误导性的 500「系统内部错误」；
        // K8s 清单已配 Redis 探针与启动依赖，停服窗口由编排层重启承接。
        // 识别口径：异常链上的 Redis/Lettuce 异常类型——不按消息文本匹配（第三方文案不可控），
        // 也不再泛化到 Spring DAO 的 QueryTimeoutException（SQL 查询超时会被误判成 Redis 故障）
        if (isRedisFailure(e)) {
            log.error("event=dependency.redis.unavailable reason={}", rootMessage(e), e);
            return Result.fail(503, "缓存服务暂不可用，请稍后重试");
        }
        log.error("event=req.unhandled.error", e);
        return Result.fail(500, "系统内部错误");
    }

    /** Redis 故障识别：异常链上任一类型属于 Redis/Lettuce 客户端族（SQL 超时等 DAO 异常不算） */
    private static boolean isRedisFailure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String cls = t.getClass().getName().toLowerCase();
            if (cls.contains("redis") || cls.startsWith("io.lettuce.")) {
                return true;
            }
        }
        return false;
    }

    /** 客户端断连识别：AsyncRequestNotUsable 或根因为连接被中止/重置类 IOException */
    private static boolean isClientAbort(Throwable e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof org.springframework.web.context.request.async.AsyncRequestNotUsableException) {
                return true;
            }
            if (t instanceof java.io.IOException io) {
                String msg = String.valueOf(io.getMessage()).toLowerCase();
                if (io instanceof org.apache.catalina.connector.ClientAbortException
                        || msg.contains("connection reset") || msg.contains("broken pipe")
                        || msg.contains("connection aborted") || msg.contains("forcibly closed")
                        || msg.contains("远程主机强迫关闭") || msg.contains("中止了一个已建立的连接")) {
                    return true;
                }
            }
            t = t.getCause();
        }
        return false;
    }

    private static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null) {
            t = t.getCause();
        }
        return String.valueOf(t.getMessage());
    }
}
