package com.energy.common.result;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 统一返回结构。
 *
 * @param <T> 业务数据类型
 */
@Data
public class Result<T> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 业务状态码：0=成功，其它=失败 */
    private int code;

    /** 提示信息 */
    private String message;

    /** 业务数据 */
    private T data;

    /**
     * 成功返回。
     *
     * @param data 业务数据
     * @param <T>  数据类型
     * @return 包装结果
     */
    public static <T> Result<T> success(T data) {
        Result<T> r = new Result<>();
        r.setCode(0);
        r.setMessage("ok");
        r.setData(data);
        return r;
    }

    /**
     * 成功返回（无数据）。
     *
     * @param <T> 数据类型
     * @return 包装结果
     */
    public static <T> Result<T> success() {
        return success(null);
    }

    /**
     * 失败返回。
     *
     * @param code    错误码
     * @param message 错误信息
     * @param <T>     数据类型
     * @return 包装结果
     */
    public static <T> Result<T> fail(int code, String message) {
        Result<T> r = new Result<>();
        r.setCode(code);
        r.setMessage(message);
        return r;
    }

    /**
     * 失败返回（默认 500）。
     *
     * @param message 错误信息
     * @param <T>     数据类型
     * @return 包装结果
     */
    public static <T> Result<T> fail(String message) {
        return fail(500, message);
    }
}
