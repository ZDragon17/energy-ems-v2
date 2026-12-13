package com.energy.common.exception;

import lombok.Getter;

import java.io.Serial;

/**
 * 业务异常：可预期的业务错误，全局处理器会转成 Result.fail。
 */
@Getter
public class BusinessException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 错误码 */
    private final int code;

    /**
     * 构造业务异常（默认 400 客户端输入/业务规则拒绝）。
     *
     * <p>语义约定（R128 全库清扫后口径）：单参构造只用于「调用方输入非法或业务规则拒绝」；
     * 服务器内部故障（解析/序列化失败等）须显式 {@code new BusinessException(500, …)}；
     * 状态冲突（重复占名/账期锁定/任务接管等）须显式 409；限流 429；禁用 403。</p>
     *
     * @param message 错误信息
     */
    public BusinessException(String message) {
        this(400, message);
    }

    /**
     * 构造业务异常。
     *
     * @param code    错误码
     * @param message 错误信息
     */
    public BusinessException(int code, String message) {
        super(message);
        this.code = code;
    }
}
