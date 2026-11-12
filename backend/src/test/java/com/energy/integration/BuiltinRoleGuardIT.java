package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 内置角色保护契约（R103 走查实证缺陷的回归）：
 *
 * <p>超管此前可在平台角色页删掉 id=1 的 SUPER_ADMIN（角色码是 Sa-Token 鉴权锚点，
 * 锚点被软删后登录角色判定失效）。修复后：SUPER_ADMIN / admin 两个保留码的角色
 * 改/删/分配菜单全部 403；新建占用保留码 403；非保留码私有角色不受影响。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class BuiltinRoleGuardIT extends AbstractIT {

    private String adminToken;

    @BeforeEach
    void setUp() {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange(
                "/api/auth/login", HttpMethod.POST,
                new HttpEntity<>("{\"username\":\"admin\",\"password\":\"admin123\"}", h), Map.class);
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        assertNotNull(data, "admin 登录失败");
        adminToken = (String) data.get("token");
    }

    @AfterEach
    void restore() {
        // 保障后续用例：SUPER_ADMIN 角色行必须存在且未删（历史遗留缺陷可能在库中留下软删行）
        jdbcTemplate.update("UPDATE sys_role SET deleted=0 WHERE id=1 AND code='SUPER_ADMIN'");
    }

    @Test
    void deleteBuiltinSuperAdminRejected() {
        Map<String, Object> body = exchange("DELETE", "/api/system/roles/1", null);
        assertEquals(403, ((Number) body.get("code")).intValue(), "删除内置 SUPER_ADMIN 应 403");
    }

    @Test
    void updateBuiltinSuperAdminRejected() {
        Map<String, Object> body = exchange("PUT", "/api/system/roles/1",
                "{\"code\":\"SUPER_ADMIN\",\"name\":\"改名尝试\"}");
        assertEquals(403, ((Number) body.get("code")).intValue(), "改内置 SUPER_ADMIN 应 403");
    }

    @Test
    void assignMenusOnBuiltinRejected() {
        Map<String, Object> body = exchange("POST", "/api/system/roles/1/menus",
                "{\"menuIds\":[]}");
        assertEquals(403, ((Number) body.get("code")).intValue(), "内置角色分配菜单应 403");
    }

    @Test
    void createWithReservedCodeRejected() {
        Map<String, Object> body = exchange("POST", "/api/system/roles",
                "{\"code\":\"SUPER_ADMIN\",\"name\":\"R103 抢注\"}");
        assertEquals(403, ((Number) body.get("code")).intValue(), "新建占用 SUPER_ADMIN 码应 403");
        body = exchange("POST", "/api/system/roles", "{\"code\":\"admin\",\"name\":\"R103 抢注 admin\"}");
        assertEquals(403, ((Number) body.get("code")).intValue(), "新建占用 admin 码应 403");
    }

    @Test
    void normalPrivateRoleStillDeletable() {
        // 建一个非保留码私有角色 → 删除 → 断言 409/0 均可（可删证明保护只针对保留码）
        Map<String, Object> body = exchange("POST", "/api/system/roles",
                "{\"code\":\"r103tmp\",\"name\":\"R103 临时\"}");
        assertEquals(0, ((Number) body.get("code")).intValue(), "非保留码角色应可创建");
        // 反查 id（平台视角私有角色可见：R54 语义——pageRoles 排除的是租户锚点，自建私有可见）
        Map<String, Object> list = exchange("GET", "/api/system/roles?pageNum=1&pageSize=100", null);
        Long id = null;
        for (Map<String, Object> r : (List<Map<String, Object>>) ((Map<String, Object>) list.get("data")).get("records")) {
            if ("r103tmp".equals(r.get("code"))) {
                id = ((Number) r.get("id")).longValue();
            }
        }
        assertNotNull(id, "应能反查到临时角色");
        Map<String, Object> del = exchange("DELETE", "/api/system/roles/" + id, null);
        assertEquals(0, ((Number) del.get("code")).intValue(), "非保留码角色应可删除");
    }

    private Map<String, Object> exchange(String method, String url, String json) {
        HttpHeaders h = new HttpHeaders();
        h.set("Authorization", "Bearer " + adminToken);
        if (json != null) {
            h.setContentType(MediaType.APPLICATION_JSON);
        }
        ResponseEntity<Map> resp = restTemplate.exchange(url, HttpMethod.valueOf(method),
                new HttpEntity<>(json, h), Map.class);
        assertNotNull(resp.getBody(), "响应体为空: " + url);
        return resp.getBody();
    }
}
