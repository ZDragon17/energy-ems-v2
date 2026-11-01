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
        return Result.fail(403, "无权限：" + e.getPermission());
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
     * 兜底未知异常。
     *
     * @param e 未知异常
     * @return 500
     */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleOther(Exception e) {
        log.error("unhandled error", e);
        return Result.fail(500, "系统内部错误");
    }
}
