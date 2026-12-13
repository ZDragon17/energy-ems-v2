package com.energy.common.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClientIpTest {

    private MockHttpServletRequest req(String remote, String realIp, String xff) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr(remote);
        if (realIp != null) {
            r.addHeader("X-Real-IP", realIp);
        }
        if (xff != null) {
            r.addHeader("X-Forwarded-For", xff);
        }
        return r;
    }

    @Test
    @DisplayName("对端是内网/回环（经 nginx 转入）→ 采信 X-Real-IP")
    void trustsRealIpFromInternalPeer() {
        assertEquals("203.0.113.9", ClientIp.resolve(req("172.18.0.3", "203.0.113.9", null)));
        assertEquals("203.0.113.9", ClientIp.resolve(req("127.0.0.1", "203.0.113.9", null)));
        assertEquals("203.0.113.9", ClientIp.resolve(req("10.1.2.3", "203.0.113.9", null)));
    }

    @Test
    @DisplayName("对端是公网（后端被直接暴露）→ 忽略 X-Real-IP，防伪造绕过限流")
    void ignoresRealIpFromPublicPeer() {
        assertEquals("198.51.100.7", ClientIp.resolve(req("198.51.100.7", "1.2.3.4", null)));
    }

    @Test
    @DisplayName("X-Forwarded-For 一律不采信（首段客户端可伪造）")
    void ignoresXForwardedFor() {
        assertEquals("172.18.0.3", ClientIp.resolve(req("172.18.0.3", null, "6.6.6.6, 172.18.0.1")));
    }

    @Test
    @DisplayName("X-Real-IP 非 IP 字面量 → 回落到对端地址")
    void fallsBackWhenRealIpMalformed() {
        assertEquals("172.18.0.3", ClientIp.resolve(req("172.18.0.3", "not an ip!", null)));
    }

    @Test
    @DisplayName("无请求上下文 → unknown")
    void unknownWithoutRequestContext() {
        assertEquals(ClientIp.UNKNOWN, ClientIp.current());
    }
}
