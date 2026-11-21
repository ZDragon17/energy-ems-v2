package com.energy.integration;

import com.energy.common.realtime.RealtimePushService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SSE 实时事件流（GET /api/realtime/stream）端到端：HTTP 订阅 → 服务端 publish →
 * 订阅方按行收到 event/data；租户过滤（他租户事件不可见）。
 *
 * <p>用 JDK HttpClient 的 ofLines 消费流；事件到达轮询断言（SSE 无确认语义）。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class RealtimeStreamIT extends AbstractIT {

    @Autowired
    private RealtimePushService pushService;

    @Test
    void subscriberReceivesOwnTenantEventsAndFiltersOthers() throws Exception {
        String token = login("admin", "admin123");
        List<String> lines = new CopyOnWriteArrayList<>();

        HttpClient client = HttpClient.newHttpClient();
        String root = restTemplate.getRootUri();
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create(root.endsWith("/") ? root.substring(0, root.length() - 1) + "/api/realtime/stream"
                                : root + "/api/realtime/stream"))
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();
        HttpResponse<java.util.stream.Stream<String>> response =
                client.send(request, HttpResponse.BodyHandlers.ofLines());
        assertEquals(200, response.statusCode());
        // 流必须被持续消费，否则 TCP 窗口塞满会阻塞服务端发送
        Thread consumeThread = Thread.ofPlatform().daemon().start(() -> response.body().forEach(lines::add));

        // 订阅成功事件先到
        assertTrue(waitUntil(() -> linesContains(lines, "event:connected"), 5_000),
                "订阅后应先收到 connected 事件, got=" + lines);

        // 本租户事件可见
        pushService.alertFired(1L, 200L, 201L, 9L, 9001L, "urgent", "testSse", 95, "SSE 集成测试告警");
        assertTrue(waitUntil(() -> frameReceived(lines, "alert.fired", "\"message\":\"SSE 集成测试告警\""), 5_000),
                "同租户告警事件应到达订阅方, got=" + lines);

        // 他租户事件不可见（租户过滤）
        pushService.alertFired(2L, 999L, 999L, 9L, 9002L, "info", "otherTenant", 1, "他租户不应看到");
        Thread.sleep(300);
        assertTrue(lines.stream().noneMatch(l -> l.contains("他租户不应看到")),
                "他租户事件不应到达订阅方");

        // 全租户广播（tenantId=null）可见。telemetryTick 带 1s 限流（防遥测冲刷刷屏），
        // 共享测试上下文里的后台遥测/模拟器冲刷可能先占限流窗口，把本测试的手动 tick
        // 合法吞掉——未收到帧时等限流窗口过期后换值重试，而不是靠碰运气。
        boolean tickReceived = false;
        for (int attempt = 0; attempt < 3 && !tickReceived; attempt++) {
            int frames = 7 + attempt;
            pushService.telemetryTick(frames);
            tickReceived = waitUntil(() -> frameReceived(lines, "telemetry.tick", "\"frames\":" + frames), 1_500);
            if (!tickReceived) {
                Thread.sleep(1_100);
            }
        }
        assertTrue(tickReceived, "全租户 telemetry.tick 应到达订阅方, got=" + lines);

        consumeThread.interrupt();
    }

    private boolean linesContains(List<String> lines, String prefix) {
        return lines.stream().anyMatch(l -> l.startsWith(prefix));
    }

    /** 判断某事件帧（event 行与其后的 data 行相邻出现） */
    private boolean frameReceived(List<String> lines, String event, String dataFragment) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith("event:" + event)
                    && i + 1 < lines.size()
                    && lines.get(i + 1).startsWith("data:")
                    && lines.get(i + 1).contains(dataFragment)) {
                return true;
            }
        }
        return false;
    }

    private boolean waitUntil(java.util.function.BooleanSupplier condition, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(100);
        }
        return condition.getAsBoolean();
    }

    private String login(String username, String password) {
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        var resp = restTemplate.exchange("/api/auth/login", org.springframework.http.HttpMethod.POST,
                new org.springframework.http.HttpEntity<>(Map.of("username", username, "password", password), headers),
                Map.class);
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        return String.valueOf(data.get("token"));
    }
}
