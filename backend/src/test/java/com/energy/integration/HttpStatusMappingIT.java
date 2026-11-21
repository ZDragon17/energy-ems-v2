package com.energy.integration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 信封错误码同步成真实 HTTP 状态码（ResultStatusAdvice），body 信封保持不变。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class HttpStatusMappingIT extends AccessITBase {

    @Test
    void errorEnvelopeCarriesMatchingHttpStatus() {
        String token = login("admin", "admin123");

        // 成功：200 + code 0
        ResponseEntity<Map> ok = get("/api/auth/me", token);
        assertEquals(200, ok.getStatusCode().value());
        assertEquals(0, code(ok));

        // 未登录：401
        ResponseEntity<Map> anon = restTemplate.exchange("/api/sites", HttpMethod.GET,
                new HttpEntity<>(new HttpHeaders()), Map.class);
        assertEquals(401, anon.getStatusCode().value());
        assertEquals(401, code(anon));

        // 已登录访问不存在路径：404
        ResponseEntity<Map> missing = get("/api/no-such-endpoint", token);
        assertEquals(404, missing.getStatusCode().value());
        assertEquals(404, code(missing));

        // 请求体格式错误：400
        HttpHeaders json = new HttpHeaders();
        json.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> badBody = restTemplate.exchange("/api/auth/login", HttpMethod.POST,
                new HttpEntity<>("{not json", json), Map.class);
        assertEquals(400, badBody.getStatusCode().value());
        assertEquals(400, code(badBody));

        // 方法不支持：405
        ResponseEntity<Map> wrongMethod = post("/api/auth/me", Map.of(), token);
        assertEquals(405, wrongMethod.getStatusCode().value());
        assertEquals(405, code(wrongMethod));
    }
}
