package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * 权限闭环 IT 基类：在 {@link AbstractIT} 的真实 PG 之上显式隔离 Redis 与外部链路。
 *
 * <ul>
 *   <li>Redis 使用逻辑 DB 15（不 flush 共享实例、不触碰 db 0 的既有会话键）；
 *       密码走项目既有 .env 配置，不在此硬编码。</li>
 *   <li>关闭遥测模拟器、Kafka 总线、MQTT、账单/收益定时调度（本批 IT 不测这些链路）。</li>
 * </ul>
 */
abstract class AccessITBase extends AbstractIT {

    @DynamicPropertySource
    static void accessProps(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.database", () -> "15");
        registry.add("energy.simulator.enabled", () -> "false");
        registry.add("energy.bus.enabled", () -> "false");
        registry.add("mqtt.enabled", () -> "false");
        registry.add("energy.billing.schedule-enabled", () -> "false");
    }

    @AfterEach
    void resetTenantStatus() {
        // 防御：个别用例失败时也不把租户 1 留在停用态，影响同 JVM 其他测试
        jdbcTemplate.update("UPDATE sys_tenant SET status = 1 WHERE id = 1");
    }

    /** 登录并返回 token（HTTP 真实登录）。 */
    protected String login(String username, String password) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange("/api/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("username", username, "password", password), headers), Map.class);
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        if (data == null) {
            throw new IllegalStateException("登录失败: " + resp.getBody());
        }
        return String.valueOf(data.get("token"));
    }

    /** 业务信封 code（错误时 HTTP 状态码与 body.code 同值，ResultStatusAdvice）。 */
    protected int code(ResponseEntity<Map> resp) {
        Object c = resp.getBody().get("code");
        return c instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(c));
    }

    protected boolean waitUntil(BooleanSupplier condition, long timeoutMillis) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(100);
        }
        return condition.getAsBoolean();
    }

    /** SSE 探针：真实 HTTP 流订阅，线程持续消费；服务端关流后 closed=true。 */
    protected final class SseProbe implements AutoCloseable {
        private final java.util.List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
        private final java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
        private Thread consumer;

        SseProbe open(String token) throws Exception {
            String root = restTemplate.getRootUri();
            String url = (root.endsWith("/") ? root.substring(0, root.length() - 1) : root) + "/api/realtime/stream";
            java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                    .header("Authorization", "Bearer " + token).GET().build();
            java.net.http.HttpResponse<java.util.stream.Stream<String>> response =
                    client.send(request, java.net.http.HttpResponse.BodyHandlers.ofLines());
            consumer = Thread.ofPlatform().daemon().start(() -> {
                try {
                    response.body().forEach(lines::add);
                } catch (Exception ignored) {
                    // 客户端主动断开/服务端关流
                } finally {
                    closed.set(true);
                }
            });
            return this;
        }

        boolean hasLine(String prefix) {
            return lines.stream().anyMatch(l -> l.startsWith(prefix));
        }

        boolean closed() {
            return closed.get();
        }

        java.util.List<String> lines() {
            return lines;
        }

        @Override
        public void close() {
            if (consumer != null) {
                consumer.interrupt();
            }
        }
    }
    protected HttpHeaders bearer(String token) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(token);
        h.setContentType(MediaType.APPLICATION_JSON);
        return h;
    }

    protected ResponseEntity<Map> get(String path, String token) {
        return restTemplate.exchange(path, HttpMethod.GET, new HttpEntity<Void>(bearer(token)), Map.class);
    }

    protected ResponseEntity<Map> post(String path, Object body, String token) {
        return restTemplate.exchange(path, HttpMethod.POST, new HttpEntity<>(body, bearer(token)), Map.class);
    }

    protected ResponseEntity<Map> put(String path, Object body, String token) {
        return restTemplate.exchange(path, HttpMethod.PUT, new HttpEntity<>(body, bearer(token)), Map.class);
    }
}
