package com.energy.ocpp;

import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;

import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * 异常 → OCPP 2.0.1 CALLERROR 错误码映射（设计 §4.3）。
 *
 * <pre>
 * FormatError   : 帧解析 / schema 校验 / 业务输入错误（BusinessException 400）
 * ProtocolError : action 未注册 / 状态机不匹配（BusinessException 404/405/409）
 * SecurityError : SN 不符 / Key 与设备不符（BusinessException 401/403 或 security()）
 * InternalError : DB/IO/未知异常（不回显原始异常文本）
 * </pre>
 *
 * <p>业务上的"拒绝"（如 Authorize=Invalid）不在此映射——那属于合法 CALLRESULT。</p>
 */
public final class OcppErrorMapper {

    /** OCPP 标准错误码：帧格式错误。 */
    public static final String FORMAT_ERROR = "FormatError";
    /** OCPP 标准错误码：协议层不匹配。 */
    public static final String PROTOCOL_ERROR = "ProtocolError";
    /** OCPP 标准错误码：安全校验失败。 */
    public static final String SECURITY_ERROR = "SecurityError";
    /** OCPP 标准错误码：服务端内部错误。 */
    public static final String INTERNAL_ERROR = "InternalError";

    private static final int MAX_DESCRIPTION = 512;

    private OcppErrorMapper() {
    }

    /** 映射后的错误码与描述。 */
    public record MappedError(String code, String description) {
    }

    /** 消息阶段发现的安全类失败（SN 不符等）。 */
    public static final class SecurityFailure extends RuntimeException {
        public SecurityFailure(String message) {
            super(message);
        }
    }

    /** 协议层失败（未注册 action 等）。 */
    public static final class ProtocolFailure extends RuntimeException {
        public ProtocolFailure(String message) {
            super(message);
        }
    }

    /**
     * 构造安全类失败。
     *
     * @param message 固定原因码（不得含密钥/原文 payload）
     * @return 异常实例
     */
    public static SecurityFailure security(String message) {
        return new SecurityFailure(message);
    }

    /**
     * 构造协议类失败。
     *
     * @param message 固定原因码
     * @return 异常实例
     */
    public static ProtocolFailure protocol(String message) {
        return new ProtocolFailure(message);
    }

    /**
     * 把任意异常映射为 OCPP CALLERROR。
     *
     * @param throwable 原始异常
     * @return 安全、脱敏的错误码与描述
     */
    public static MappedError map(Throwable throwable) {
        Throwable root = unwrap(throwable);
        if (root instanceof SecurityFailure) {
            return new MappedError(SECURITY_ERROR, describe(root));
        }
        if (root instanceof ProtocolFailure) {
            return new MappedError(PROTOCOL_ERROR, describe(root));
        }
        if (root instanceof BusinessException business) {
            return mapBusiness(business);
        }
        if (root instanceof IllegalArgumentException || root instanceof JsonProcessingException) {
            return new MappedError(FORMAT_ERROR, describe(root));
        }
        // 未知异常不回显 message：可能含 SQL、payload 或密钥
        return new MappedError(INTERNAL_ERROR, "internal error");
    }

    private static MappedError mapBusiness(BusinessException business) {
        int code = business.getCode();
        if (code == 400) {
            return new MappedError(FORMAT_ERROR, describe(business));
        }
        if (code == 401 || code == 403) {
            return new MappedError(SECURITY_ERROR, describe(business));
        }
        if (code == 404 || code == 405 || code == 409 || code == 422 || code == 501) {
            return new MappedError(PROTOCOL_ERROR, describe(business));
        }
        return new MappedError(INTERNAL_ERROR, "internal error");
    }

    private static Throwable unwrap(Throwable throwable) {
        Throwable current = throwable == null ? new RuntimeException("unknown error") : throwable;
        int guard = 0;
        while (guard++ < 8
                && (current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static String describe(Throwable throwable) {
        String message = OcppLogSanitizer.excerpt(throwable.getMessage(), MAX_DESCRIPTION);
        return message.isEmpty() ? "operation rejected" : message;
    }
}
