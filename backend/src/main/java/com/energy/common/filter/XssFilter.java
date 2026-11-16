package com.energy.common.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * XSS 防护过滤器：对请求参数值做 HTML 转义（HtmlUtils.htmlEscape）。
 *
 * <p>只转义 parameter，不处理请求体 —— JSON body 由 @RequestBody 走 Jackson 反序列化，
 * 在过滤器里读流转义反而会破坏现有 JSON 接口；文件上传（multipart）整体跳过，
 * 避免转义破坏二进制流语义。输出侧转义仍是最终防线，本过滤器堵的是
 * 参数回显 / 存储型 XSS 的常见入口。</p>
 *
 * <p>注册顺序在 TraceIdFilter 之前（HIGHEST+1 对 HIGHEST+2），保证后续过滤器与鉴权环节看到的已是转义后的参数。</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class XssFilter extends OncePerRequestFilter {

    /** multipart 请求 Content-Type 前缀 */
    private static final String MULTIPART_PREFIX = "multipart/";

    /**
     * 文件上传请求直接放行，不包转义包装器。
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String contentType = request.getContentType();
        return contentType != null && contentType.toLowerCase().startsWith(MULTIPART_PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        filterChain.doFilter(new XssParamRequest(request), response);
    }

    /**
     * 参数转义包装器：getParameter / getParameterValues / getParameterMap
     * 三个入口全覆盖，避免只改单个方法时其余入口漏网。
     */
    private static class XssParamRequest extends HttpServletRequestWrapper {

        XssParamRequest(HttpServletRequest request) {
            super(request);
        }

        @Override
        public String getParameter(String name) {
            return escape(super.getParameter(name));
        }

        @Override
        public String[] getParameterValues(String name) {
            String[] values = super.getParameterValues(name);
            if (values == null) {
                return null;
            }
            return escapeAll(values);
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            Map<String, String[]> raw = super.getParameterMap();
            // 新建副本返回：容器原始 map 不可变，也不应被本过滤器改动
            Map<String, String[]> escaped = new LinkedHashMap<>(raw.size());
            for (Map.Entry<String, String[]> entry : raw.entrySet()) {
                escaped.put(entry.getKey(), escapeAll(entry.getValue()));
            }
            return escaped;
        }

        private String[] escapeAll(String[] values) {
            String[] escaped = new String[values.length];
            for (int i = 0; i < values.length; i++) {
                escaped[i] = escape(values[i]);
            }
            return escaped;
        }

        private String escape(String value) {
            return value == null ? null : HtmlUtils.htmlEscape(value);
        }
    }
}
