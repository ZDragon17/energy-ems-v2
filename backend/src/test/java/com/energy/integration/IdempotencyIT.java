package com.energy.integration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 服务端幂等契约（IdempotencyFilter）：以「新增站点」的落库行数作为副作用计数。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class IdempotencyIT extends AccessITBase {

    private ResponseEntity<Map> createSite(String token, String idemKey, String name) {
        HttpHeaders headers = bearer(token);
        if (idemKey != null) {
            headers.set("Idempotency-Key", idemKey);
        }
        return restTemplate.exchange("/api/sites", HttpMethod.POST,
                new HttpEntity<>(Map.of("name", name, "type", "factory"), headers), Map.class);
    }

    private int siteCount(String name) {
        Integer n = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM site WHERE name = ?", Integer.class, name);
        return n == null ? 0 : n;
    }

    private int createAuditCount() {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_operation_log WHERE method LIKE '%SiteController.create'", Integer.class);
        return n == null ? 0 : n;
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }

    @Test
    void sameKeyExecutesOnceAndReplaysResult() {
        String token = login("admin", "admin123");
        String key = newKey();
        String name = "IDEM-" + key;

        ResponseEntity<Map> first = createSite(token, key, name);
        ResponseEntity<Map> second = createSite(token, key, name);

        assertEquals(200, first.getStatusCode().value());
        assertNull(first.getHeaders().getFirst("Idempotent-Replayed"));
        assertEquals(200, second.getStatusCode().value());
        assertEquals("true", second.getHeaders().getFirst("Idempotent-Replayed"));
        assertEquals(first.getBody().get("data"), second.getBody().get("data"), "回放应返回首次的站点 ID");
        assertEquals(1, siteCount(name), "同键重复请求只应创建一个站点");
    }

    @Test
    void sameKeyWithDifferentBodyIsRejected() {
        String token = login("admin", "admin123");
        String key = newKey();
        String name = "IDEM-" + key;

        createSite(token, key, name);
        ResponseEntity<Map> conflict = createSite(token, key, name + "-other");

        assertEquals(422, conflict.getStatusCode().value());
        assertEquals(422, code(conflict));
        assertEquals(0, siteCount(name + "-other"));
    }

    @Test
    void requestsWithoutKeyAreNotDeduplicated() throws Exception {
        String token = login("admin", "admin123");
        String name = "IDEM-NOKEY-" + newKey();
        int before = createAuditCount();

        ResponseEntity<Map> first = createSite(token, null, name);
        ResponseEntity<Map> second = createSite(token, null, name);

        assertNull(first.getHeaders().getFirst("Idempotent-Replayed"));
        assertNull(second.getHeaders().getFirst("Idempotent-Replayed"));
        assertTrue(waitUntil(() -> createAuditCount() >= before + 2, 5000), "无键请求应各自执行并各自审计");
    }

    @Test
    void failedRequestReleasesKeyForRetry() {
        String token = login("admin", "admin123");
        String key = newKey();
        String name = "IDEM-" + key;

        ResponseEntity<Map> bad = createSite(token, key, " ");
        assertEquals(400, bad.getStatusCode().value());

        ResponseEntity<Map> retry = createSite(token, key, name);
        assertEquals(200, retry.getStatusCode().value());
        assertNull(retry.getHeaders().getFirst("Idempotent-Replayed"), "失败不应被缓存回放");
        assertEquals(1, siteCount(name));
    }

    @Test
    void sameKeyOnDifferentPathIsIndependent() {
        String token = login("admin", "admin123");
        String key = newKey();
        String name = "IDEM-" + key;
        Object id = createSite(token, key, name).getBody().get("data");

        HttpHeaders headers = bearer(token);
        headers.set("Idempotency-Key", key);
        ResponseEntity<Map> update = restTemplate.exchange("/api/sites/" + id, HttpMethod.PUT,
                new HttpEntity<>(Map.of("name", name + "-u", "type", "factory"), headers), Map.class);

        assertEquals(200, update.getStatusCode().value());
        assertNull(update.getHeaders().getFirst("Idempotent-Replayed"), "作用域含路径：同键不同接口不共享结果");
        assertEquals(1, siteCount(name + "-u"));
    }

    @Test
    void concurrentSameKeyCreatesOnce() throws Exception {
        String token = login("admin", "admin123");
        String key = newKey();
        String name = "IDEM-" + key;
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<Map>>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                return createSite(token, key, name);
            }));
        }
        start.countDown();
        for (Future<ResponseEntity<Map>> f : futures) {
            int status = f.get().getStatusCode().value();
            assertTrue(status == 200 || status == 409, "并发重复只能是成功/回放或处理中冲突，实际 " + status);
        }
        pool.shutdown();

        assertEquals(1, siteCount(name), "并发同键只应落一条记录");
    }
}
