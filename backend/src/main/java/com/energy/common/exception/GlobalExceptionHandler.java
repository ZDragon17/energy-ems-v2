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
        log.warn("business error: {}", e.getMessage());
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
        return Result.fail(400, "请求体格式错误（JSON 解析失败）");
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
     * <p>客户端断连（SSE 长连接客户端中途退出是常态）时响应已提交/不可写——
     * 此时任何 Result 写入都会再抛 HttpMessageNotWritableException，噪音翻倍；
     * 检测到即降级为 warn 并返回 null（Spring 跳过写入）。</p>
     *
     * @param e        未知异常
     * @param response 当前响应（判断提交状态）
     * @return 500；响应已提交/断连时为 null
     */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleOther(Exception e, HttpServletResponse response) {
        if (response.isCommitted() || isClientAbort(e)) {
            log.warn("client aborted connection, skip error response: {}", rootMessage(e));
            return null;
        }
        // Redis 故障特判（R29 实测）：Sa-Token 会话存 Redis，Redis 停服时所有带会话校验的
        // 请求抛 QueryTimeoutException（Lettuce 2s 超时，Spring DAO 转换）——
        // 返回 503 + 明确语义（依赖暂不可用），而非误导性的 500「系统内部错误」；
        // K8s 清单已配 Redis 探针与启动依赖，停服窗口由编排层重启承接
        if (isRedisFailure(e)) {
            log.error("redis dependency unavailable: {}", rootMessage(e));
            return Result.fail(503, "缓存服务暂不可用，请稍后重试");
        }
        log.error("unhandled error", e);
        return Result.fail(500, "系统内部错误");
    }

    /** Redis 故障识别：异常类型/消息/根因链任一命中 Redis/QueryTimeout 特征 */
    private static boolean isRedisFailure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String cls = t.getClass().getName().toLowerCase();
            String msg = String.valueOf(t.getMessage()).toLowerCase();
            if (cls.contains("redis") || msg.contains("redis")
                    || t instanceof org.springframework.dao.QueryTimeoutException) {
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
                if (msg.contains("abort") || msg.contains("中止") || msg.contains("connection reset")
                        || msg.contains("broken pipe")) {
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
