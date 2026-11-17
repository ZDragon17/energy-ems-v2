package com.energy.common.support;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.net.InetAddress;
import java.util.regex.Pattern;

/**
 * 客户端 IP 解析（安全判定用，如登录限流）。
 *
 * <p>只在直连对端是内网/回环地址（= 请求经反向代理转入）时才采信 {@code X-Real-IP}，
 * 该头由 nginx 以 {@code $remote_addr} 覆盖写入，客户端无法伪造；对端是公网地址时
 * 说明后端被直接暴露，忽略一切转发头，防止攻击者逐请求伪造 IP 绕过按 IP 的限流。
 * 刻意不用 {@code X-Forwarded-For}：它会拼接客户端自带的值，首段可伪造。</p>
 *
 * <p>多层代理（如 k8s Ingress 在 web nginx 之前）时，nginx 的 {@code $remote_addr}
 * 是 Ingress 地址，需先在 nginx 启用 real_ip 模块还原，否则全体用户会共用一个 IP。</p>
 */
public final class ClientIp {

    /** 无请求上下文（非 web 线程）时的占位值 */
    public static final String UNKNOWN = "unknown";

    private static final Pattern IP_LITERAL = Pattern.compile("[0-9a-fA-F:.]{2,45}");

    private ClientIp() {
    }

    /**
     * 解析当前请求的客户端 IP；无请求上下文返回 {@link #UNKNOWN}。
     */
    public static String current() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return resolve(attrs.getRequest());
        }
        return UNKNOWN;
    }

    /**
     * 解析指定请求的客户端 IP。
     */
    public static String resolve(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (remote == null || remote.isBlank()) {
            return UNKNOWN;
        }
        if (isInternal(remote)) {
            String real = request.getHeader("X-Real-IP");
            if (real != null) {
                real = real.trim();
                if (IP_LITERAL.matcher(real).matches()) {
                    return real;
                }
            }
        }
        return remote;
    }

    private static boolean isInternal(String addr) {
        if (!IP_LITERAL.matcher(addr).matches()) {
            return false;
        }
        try {
            // 已校验为 IP 字面量，getByName 不会触发 DNS 解析
            InetAddress a = InetAddress.getByName(addr);
            return a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress();
        } catch (Exception e) {
            return false;
        }
    }
}
