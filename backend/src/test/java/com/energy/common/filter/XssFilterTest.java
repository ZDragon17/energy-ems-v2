package com.energy.common.filter;

import jakarta.servlet.ServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * {@link XssFilter}：query/表单参数三个读取入口均被 HTML 转义；multipart 与 JSON 体不被改动。
 */
class XssFilterTest {

    private static final String RAW = "<script>alert('x')</script>&a=\"b\"";
    private static final String ESCAPED = "&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;&amp;a=&quot;b&quot;";

    private final XssFilter filter = new XssFilter();

    private ServletRequest run(MockHttpServletRequest req) throws Exception {
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, new MockHttpServletResponse(), chain);
        return chain.getRequest();
    }

    @Test
    void getParameter被转义() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/x");
        req.setParameter("q", RAW);
        assertEquals(ESCAPED, run(req).getParameter("q"));
    }

    @Test
    void getParameterValues逐个转义() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/x");
        req.setParameter("q", "<a>", "b&c");
        assertArrayEquals(new String[]{"&lt;a&gt;", "b&amp;c"}, run(req).getParameterValues("q"));
    }

    @Test
    void getParameterMap返回转义副本且不改原请求() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/x");
        req.setParameter("q", "<a>");
        Map<String, String[]> map = run(req).getParameterMap();
        assertArrayEquals(new String[]{"&lt;a&gt;"}, map.get("q"));
        assertEquals("<a>", req.getParameter("q"));
    }

    @Test
    void 不存在的参数与普通文本保持原样() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/x");
        req.setParameter("name", "plain-text_123");
        ServletRequest wrapped = run(req);
        assertNull(wrapped.getParameter("absent"));
        assertNull(wrapped.getParameterValues("absent"));
        assertEquals("plain-text_123", wrapped.getParameter("name"));
    }

    @Test
    void multipart请求不包装() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/upload");
        req.setContentType("multipart/form-data; boundary=x");
        req.setParameter("q", "<a>");
        ServletRequest passed = run(req);
        assertSame(req, passed);
        assertEquals("<a>", passed.getParameter("q"));
    }

    @Test
    void JSON请求体不被改动() throws Exception {
        String json = "{\"remark\":\"<b>hi</b>\"}";
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/x");
        req.setContentType("application/json");
        req.setContent(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ServletRequest wrapped = run(req);
        assertEquals(json, new String(wrapped.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
    }
}
