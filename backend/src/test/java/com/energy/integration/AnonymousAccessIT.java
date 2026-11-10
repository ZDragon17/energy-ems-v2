package com.energy.integration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * 匿名访问防回归（P0 安全洞）：
 * Sa-Token 1.39 SaInterceptor 默认 isAnnotation=true 只拦注解方法，
 * 无注解端点曾全部匿名放行（/api/devices 列表泄露、/api/devices/telemetry
 * 匿名可写）。修复后 /api/** 除显式白名单外必须登录。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AnonymousAccessIT extends AbstractIT {

    /**
     * 读类端点匿名一律业务码 401。
     */
    @Test
    void anonymousReadEndpointsRejected() {
        String[] paths = {
                "/api/devices", "/api/sites", "/api/alerts", "/api/users",
                "/api/roles", "/api/tariffs", "/api/revenue/daily",
                "/api/devices/203/state", "/api/revenue/power-curve"
        };
        for (String path : paths) {
            ResponseEntity<Map> resp = restTemplate.getForEntity(path, Map.class);
            assertNotEquals(0, resp.getBody().get("code"),
                    path + " 匿名访问不应返回 code=0");
            assertEquals(401, resp.getBody().get("code"),
                    path + " 匿名访问应返回业务码 401");
        }
    }

    /**
     * 写类端点匿名同样拒绝——遥测上报曾是匿名可写的 P0 洞。
     */
    @Test
    void anonymousTelemetryWriteRejected() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/devices/telemetry", HttpMethod.POST,
                new HttpEntity<>("{\"sn\":\"DEMO-CHG-001\",\"metric\":\"anonProbe\",\"value\":1}", h),
                Map.class);
        assertEquals(401, resp.getBody().get("code"),
                "匿名遥测上报必须被拒（P0：遥测表可被未认证方写入）");
    }

    /**
     * 登录白名单与设备认证白名单不受影响。
     */
    @Test
    void whitelistedEndpointsStayAnonymous() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/auth/login", HttpMethod.POST,
                new HttpEntity<>("{\"username\":\"nobody\",\"password\":\"wrong\"}", h),
                Map.class);
        // 未命中账号 → 非 401 的业务错误（说明请求穿过了白名单到达业务层）
        assertNotEquals(401, resp.getBody().get("code"),
                "登录接口应在白名单内放行到业务层");

        // 设备认证入口（M2.4）：匿名到达业务层，无效 Key 返回 ok=false 而非 401
        ResponseEntity<Map> devResp = restTemplate.exchange(
                "/api/device-auth/verify", HttpMethod.POST,
                new HttpEntity<>("{\"key\":\"ak_invalid\"}", h),
                Map.class);
        assertEquals(0, devResp.getBody().get("code"), "设备认证入口应在白名单内");
        assertEquals(false, ((Map<?, ?>) devResp.getBody().get("data")).get("ok"),
                "无效 Key 应返回 ok=false");
    }
}
