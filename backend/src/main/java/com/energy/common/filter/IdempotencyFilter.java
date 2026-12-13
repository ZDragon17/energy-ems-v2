package com.energy.common.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.SequenceInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 写请求幂等过滤器（opt-in）：调用方带 {@code Idempotency-Key} 头时，同一个键的重复请求
 * 不会重复执行，而是等待/回放首次结果。
 *
 * <p>只对 POST/PUT/DELETE/PATCH 且带 Authorization 的请求生效；不带键、multipart、表单提交、
 * 请求体超过 {@value #MAX_BODY_BYTES} 字节的请求原样放行（含分块传输）。</p>
 *
 * <ul>
 *   <li>键作用域 = sha256(Authorization + 方法 + 路径 + 查询串 + 幂等键)：不同用户、不同接口互不影响；</li>
 *   <li>首次请求占位 30s；占位期内重复到达 → 409「相同请求正在处理中」；</li>
 *   <li>首次 2xx 完成后缓存响应（体 ≤ 64KB，保留 10 分钟）；同键同体重复 → 原样回放并带
 *       {@code Idempotent-Replayed: true}；同键不同体 → 422；</li>
 *   <li>非 2xx（含异常）立即释放占位，允许调用方用同一个键重试；</li>
 *   <li>Redis 故障 fail-open：放行并记 warn，幂等为尽力而为（与 LoginRateLimiter 同策略）。</li>
 * </ul>
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 3)
public class IdempotencyFilter extends OncePerRequestFilter {

    static final String KEY_HEADER = "Idempotency-Key";
    static final String REPLAY_HEADER = "Idempotent-Replayed";

    private static final Pattern KEY_PATTERN = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "DELETE", "PATCH");
    private static final String REDIS_PREFIX = "idem:";
    private static final Duration IN_FLIGHT_TTL = Duration.ofSeconds(30);
    private static final Duration DONE_TTL = Duration.ofMinutes(10);
    static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final int MAX_CACHED_RESPONSE_BYTES = 64 * 1024;

    private final StringRedisTemplate redis;

    public IdempotencyFilter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!WRITE_METHODS.contains(request.getMethod())) {
            return true;
        }
        String key = request.getHeader(KEY_HEADER);
        if (key == null || !KEY_PATTERN.matcher(key).matches()) {
            return true;
        }
        String auth = request.getHeader("Authorization");
        if (auth == null || auth.isBlank()) {
            return true;
        }
        String contentType = request.getContentType();
        if (contentType != null) {
            String ct = contentType.toLowerCase();
            if (ct.startsWith("multipart/") || ct.startsWith("application/x-www-form-urlencoded")) {
                return true;
            }
        }
        return request.getContentLengthLong() > MAX_BODY_BYTES;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        InputStream raw = request.getInputStream();
        byte[] body = raw.readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            // 分块传输的超大请求体：不参与幂等，已读部分拼回去原样放行
            chain.doFilter(new CachedBodyRequest(request, new SequenceInputStream(new ByteArrayInputStream(body), raw)),
                    response);
            return;
        }
        CachedBodyRequest cachedRequest = new CachedBodyRequest(request, new ByteArrayInputStream(body));
        String redisKey = REDIS_PREFIX + scope(request);
        String bodyHash = sha256Hex(body);

        String existing;
        try {
            Boolean acquired = redis.opsForValue().setIfAbsent(redisKey, "P|" + bodyHash, IN_FLIGHT_TTL);
            existing = Boolean.TRUE.equals(acquired) ? null : redis.opsForValue().get(redisKey);
            if (!Boolean.TRUE.equals(acquired) && existing == null) {
                // 占位恰在读取前过期：本次放行，不再重复占位
                chain.doFilter(cachedRequest, response);
                return;
            }
        } catch (RuntimeException e) {
            log.warn("幂等检查 Redis 不可用，放行: {}", e.getMessage());
            chain.doFilter(cachedRequest, response);
            return;
        }

        if (existing != null) {
            rejectOrReplay(existing, bodyHash, response);
            return;
        }

        ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
        boolean stored = false;
        try {
            chain.doFilter(cachedRequest, wrapped);
            stored = storeIfSuccess(redisKey, bodyHash, wrapped);
        } finally {
            if (!stored) {
                release(redisKey);
            }
            wrapped.copyBodyToResponse();
        }
    }

    private void rejectOrReplay(String existing, String bodyHash, HttpServletResponse response) throws IOException {
        String[] parts = existing.split("\\|", 5);
        if (parts.length < 2 || !bodyHash.equals(parts[1])) {
            writeError(response, 422, "幂等键已被不同的请求内容使用");
            return;
        }
        if ("P".equals(parts[0]) || parts.length < 5) {
            writeError(response, 409, "相同请求正在处理中");
            return;
        }
        response.setStatus(Integer.parseInt(parts[2]));
        if (!parts[3].isEmpty()) {
            response.setContentType(parts[3]);
        }
        response.setHeader(REPLAY_HEADER, "true");
        response.getOutputStream().write(Base64.getDecoder().decode(parts[4]));
    }

    private boolean storeIfSuccess(String redisKey, String bodyHash, ContentCachingResponseWrapper wrapped) {
        int status = wrapped.getStatus();
        byte[] content = wrapped.getContentAsByteArray();
        if (status < 200 || status >= 300 || content.length > MAX_CACHED_RESPONSE_BYTES) {
            return false;
        }
        String contentType = wrapped.getContentType() == null ? "" : wrapped.getContentType();
        String value = "D|" + bodyHash + "|" + status + "|" + contentType + "|"
                + Base64.getEncoder().encodeToString(content);
        try {
            redis.opsForValue().set(redisKey, value, DONE_TTL);
            return true;
        } catch (RuntimeException e) {
            log.warn("幂等结果写入 Redis 失败: {}", e.getMessage());
            return false;
        }
    }

    private void release(String redisKey) {
        try {
            redis.delete(redisKey);
        } catch (RuntimeException e) {
            log.warn("幂等占位释放失败（30s 后自动过期）: {}", e.getMessage());
        }
    }

    private static void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":" + status + ",\"message\":\"" + message + "\",\"data\":null}");
    }

    private static String scope(HttpServletRequest request) {
        String raw = request.getHeader("Authorization") + '\n' + request.getMethod() + '\n'
                + request.getRequestURI() + '\n' + request.getQueryString() + '\n'
                + request.getHeader(KEY_HEADER);
        return sha256Hex(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 请求体已被过滤器读取，这里把它重新提供给后续链路。 */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final InputStream source;
        private boolean finished;

        CachedBodyRequest(HttpServletRequest request, InputStream source) {
            super(request);
            this.source = source;
        }

        @Override
        public ServletInputStream getInputStream() {
            return new ServletInputStream() {
                @Override
                public int read() throws IOException {
                    int b = source.read();
                    if (b < 0) {
                        finished = true;
                    }
                    return b;
                }

                @Override
                public boolean isFinished() {
                    return finished;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            Charset charset = encoding == null ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }
    }
}
