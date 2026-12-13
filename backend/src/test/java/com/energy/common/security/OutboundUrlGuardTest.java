package com.energy.common.security;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 出站 URL 守卫：SSRF 防护的关键用例（全部使用字面量 IP，不依赖 DNS）。
 */
class OutboundUrlGuardTest {

    private final OutboundUrlGuard guard = new OutboundUrlGuard(false);

    @Test
    void rejectsLoopbackAndPrivateRanges() {
        for (String url : new String[]{
                "http://127.0.0.1/hook", "http://127.1.2.3:8080/x", "http://localhost/x",
                "http://10.0.0.5/x", "http://172.16.0.1/x", "http://172.31.255.254/x", "http://192.168.1.10/x",
                "http://169.254.169.254/latest/meta-data", "http://0.0.0.0/x", "http://0.1.2.3/x",
                "http://100.64.0.1/x", "http://100.127.255.254/x",
                "http://[::1]/x", "http://[fc00::1]/x", "http://[fd12:3456::1]/x", "http://[fe80::1]/x"}) {
            BusinessException e = assertThrows(BusinessException.class, () -> guard.assertAllowed(url), url);
            org.junit.jupiter.api.Assertions.assertEquals(400, e.getCode(), url);
        }
    }

    @Test
    void rejectsBadSchemeAndShape() {
        for (String url : new String[]{
                null, "", "   ", "ftp://8.8.8.8/x", "file:///etc/passwd", "gopher://8.8.8.8/",
                "http:///nohost", "http://user:pass@8.8.8.8/x", "not a url", "8.8.8.8/x"}) {
            assertThrows(BusinessException.class, () -> guard.assertAllowed(url), String.valueOf(url));
        }
    }

    @Test
    void allowsPublicAddresses() {
        assertDoesNotThrow(() -> guard.assertAllowed("https://8.8.8.8/hook"));
        assertDoesNotThrow(() -> guard.assertAllowed("http://1.1.1.1:8080/a?b=c"));
        assertDoesNotThrow(() -> guard.assertAllowed("https://[2606:4700:4700::1111]/x"));
        // 边界：100.63.x 与 100.128.x 不在 CGNAT 段内，172.15/172.32 不在私网段内
        assertDoesNotThrow(() -> guard.assertAllowed("http://100.63.255.255/x"));
        assertDoesNotThrow(() -> guard.assertAllowed("http://100.128.0.1/x"));
        assertDoesNotThrow(() -> guard.assertAllowed("http://172.32.0.1/x"));
    }

    @Test
    void devSwitchAllowsPrivateTargetsButStillValidatesShape() {
        OutboundUrlGuard dev = new OutboundUrlGuard(true);
        assertDoesNotThrow(() -> dev.assertAllowed("http://127.0.0.1:9000/hook"));
        assertThrows(BusinessException.class, () -> dev.assertAllowed("ftp://127.0.0.1/x"));
    }
}
