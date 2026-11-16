package com.energy.common.result;

import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * 把信封里的错误码同步成真实 HTTP 状态码（body 不变）。
 *
 * <p>此前所有错误都是 HTTP 200 + body.code，网关/监控/重试组件看不到真实错误率。
 * 这里对任何 {@link Result} 统一处理：code 在 400..599 时把响应状态设为同值，
 * 既覆盖异常处理器的返回，也覆盖控制器直接 return Result.fail 的路径。
 * 业务码 0（成功）及非 4xx/5xx 的 code 不动。</p>
 */
@RestControllerAdvice
public class ResultStatusAdvice implements ResponseBodyAdvice<Object> {

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (body instanceof Result<?> result && result.getCode() >= 400 && result.getCode() <= 599) {
            response.setStatusCode(HttpStatusCode.valueOf(result.getCode()));
        }
        return body;
    }
}
