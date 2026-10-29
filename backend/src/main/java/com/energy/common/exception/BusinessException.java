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
     * 构造业务异常。
     *
     * @param message 错误信息
     */
    public BusinessException(String message) {
        this(500, message);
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
