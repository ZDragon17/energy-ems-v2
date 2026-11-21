package com.energy.integration;

import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 认证链路集成测试：登录 → 携带 token 取当前用户 → 无 token 访问受保护接口被拒。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class AuthIntegrationIT extends AbstractIT {

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private ObjectMapper objectMapper;

    /**
     * 完整认证闭环：admin 登录拿到 token，再用 token 访问 /me 拿到昵称，
     * 最后不带 token 访问 /api/sites 应被业务码 401 拒绝。
     */
    @Test
    void loginMeAndRejectAnonymous() throws Exception {
        // 1. 登录
        HttpHeaders loginHeaders = new HttpHeaders();
        loginHeaders.setContentType(MediaType.APPLICATION_JSON);
        String loginBody = "{\"username\":\"admin\",\"password\":\"admin123\"}";
        ResponseEntity<Map> loginResp = restTemplate.exchange(
                "/api/auth/login", HttpMethod.POST,
                new HttpEntity<>(loginBody, loginHeaders), Map.class);

        assertEquals(200, loginResp.getStatusCode().value());
        Map<String, Object> data = (Map<String, Object>) loginResp.getBody().get("data");
        assertNotNull(data, "登录返回 data 不应为空");
        String token = (String) data.get("token");
        assertNotNull(token, "登录后 token 不应为空");
        assertTrue(token.length() > 0, "token 不应是空串");

        String session = redis.opsForValue().get(StpUtil.getStpLogic().splicingKeySession(1L));
        assertNotNull(session, "登录会话应保存在 Redis");
        assertEquals("cn.dev33.satoken.dao.SaSessionForJacksonCustomized",
                objectMapper.readTree(session).path("@class").asText(), "保留旧应用可读的 Redis 类型名");

        // 2. 带 token 访问 /me，断言昵称（token-prefix: Bearer，须带前缀）
        HttpHeaders meHeaders = new HttpHeaders();
        meHeaders.set("Authorization", "Bearer " + token);
        ResponseEntity<Map> meResp = restTemplate.exchange(
                "/api/auth/me", HttpMethod.GET,
                new HttpEntity<>(meHeaders), Map.class);
        assertEquals(200, meResp.getStatusCode().value());
        Map<String, Object> meData = (Map<String, Object>) meResp.getBody().get("data");
        assertEquals("超级管理员", meData.get("nickname"), "admin 昵称应为「超级管理员」");

        // 3. 不带 token 访问 /api/sites，应被拒绝
        //    注意：全局异常处理器把 NotLoginException 转成 HTTP 401 + body.code=401（ResultStatusAdvice 同步真实状态码）
        ResponseEntity<Map> anonResp = restTemplate.exchange(
                "/api/sites", HttpMethod.GET,
                new HttpEntity<>(new HttpHeaders()), Map.class);
        assertEquals(401, anonResp.getStatusCode().value());
        assertEquals(401, anonResp.getBody().get("code"),
                "未带 token 访问受保护接口应返回业务码 401");
    }
}


