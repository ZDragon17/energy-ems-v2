package com.energy.common.security;

import com.energy.common.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * 出站 URL 守卫（SSRF 防护）：用户可配置的回调地址由服务端发起请求，
 * 必须拒绝指向本机、内网、链路本地、云元数据地址的目标。
 *
 * <p>校验口径：仅 http/https、必须有主机名、不允许内嵌账号密码；主机名解析出的
 * <b>每一个</b>地址都不得落在受限网段。保存时校验一次、每次发送前再校验一次
 * （缓解 DNS 重绑定），调用方还应禁用 HTTP 重定向。开发环境可用
 * {@code energy.notify.allow-private-targets=true} 放行内网（生产禁止）。</p>
 */
@Component
public class OutboundUrlGuard {

    private final boolean allowPrivate;

    public OutboundUrlGuard(@Value("${energy.notify.allow-private-targets:false}") boolean allowPrivate) {
        this.allowPrivate = allowPrivate;
    }

    /**
     * 校验并返回可用的 URI。
     *
     * @param url 用户提供的地址
     * @return 解析后的 URI
     * @throws BusinessException 400：格式非法或目标受限
     */
    public URI assertAllowed(String url) {
        if (url == null || url.isBlank()) {
            throw new BusinessException(400, "地址不能为空");
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(400, "地址格式不合法");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new BusinessException(400, "仅支持 http/https 地址");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new BusinessException(400, "地址缺少主机名");
        }
        if (uri.getUserInfo() != null) {
            throw new BusinessException(400, "地址不允许内嵌账号密码");
        }
        if (allowPrivate) {
            return uri;
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(uri.getHost());
        } catch (UnknownHostException e) {
            throw new BusinessException(400, "无法解析该地址的域名");
        }
        for (InetAddress a : addresses) {
            if (isRestricted(a)) {
                throw new BusinessException(400, "不允许推送到本机或内网地址");
            }
        }
        return uri;
    }

    /** 受限地址：本机/通配/链路本地/内网/组播，另含 CGNAT(100.64/10)、IPv6 ULA(fc00::/7)、0.0.0.0/8。 */
    static boolean isRestricted(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int b0 = b[0] & 0xFF;
            int b1 = b[1] & 0xFF;
            return b0 == 0 || (b0 == 100 && (b1 & 0xC0) == 0x40);
        }
        return b.length == 16 && (b[0] & 0xFE) == 0xFC;
    }
}
