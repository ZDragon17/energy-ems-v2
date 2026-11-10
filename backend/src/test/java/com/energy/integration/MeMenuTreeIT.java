package com.energy.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 「我的菜单树」接口（GET /api/system/users/me/menu-tree）：
 * 全量绑定用户得到完整树；仅分配部分菜单的角色得到剪枝树（C 按可见路径、M 沿父链上溯）。
 * 扁平 /menus 接口语义不变（两者同源于 visibleMenuPaths）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class MeMenuTreeIT extends AbstractIT {

    private static final long ROLE_ID = 9601L;
    private static final long USER_ID = 9601L;

    @Autowired
    private ObjectMapper objectMapper;

    private String adminToken;

    @BeforeEach
    void loginAdmin() {
        adminToken = login("admin", "admin123");
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM sys_role_menu WHERE role_id = ?", ROLE_ID);
        jdbcTemplate.update("DELETE FROM sys_user_role WHERE user_id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
        jdbcTemplate.update("DELETE FROM sys_role WHERE id = ?", ROLE_ID);
    }

    @Test
    void adminTreeMatchesVisiblePathsAndIsProperlyNested() throws Exception {
        JsonNode tree = getTree(adminToken);
        assertFalse(tree.isEmpty(), "SUPER_ADMIN 全量绑定（V20 种子）应得到非空树");

        List<String> paths = listPaths(adminToken);
        Set<String> cPaths = new HashSet<>();
        collectCPaths(tree, cPaths);
        assertFalse(cPaths.isEmpty());
        assertTrue(paths.containsAll(cPaths), "树中的 C 路径必须是扁平接口的子集（同源 visibleMenuPaths）");

        // 每个非根节点的父目录都在树里（剪枝不产生孤儿）
        assertTrue(hasParentForAll(tree, new HashSet<>()), "菜单树不应存在父节点被剪掉的孤儿");
    }

    @Test
    void roleAssignmentPrunesTree() throws Exception {
        String encoded = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("pass123");
        jdbcTemplate.update("INSERT INTO sys_role (id, tenant_id, code, name) VALUES (?, 1, 'MENU_TREE_TEST', '菜单树测试角色')",
                ROLE_ID);
        jdbcTemplate.update("INSERT INTO sys_user (id, tenant_id, username, password, nickname, status, deleted) "
                + "VALUES (?, 1, 'menu_tree_user', ?, '菜单树用户', 1, 0)", USER_ID, encoded);
        jdbcTemplate.update("INSERT INTO sys_user_role (user_id, role_id) VALUES (?, ?)", USER_ID, ROLE_ID);
        // 只分配「首页概览」（V20 种子 id=11，父目录 id=1）
        jdbcTemplate.update("INSERT INTO sys_role_menu (role_id, menu_id) VALUES (?, 11)", ROLE_ID);

        String token = login("menu_tree_user", "pass123");
        // 扁平接口同源：包含且仅包含该路径（先断言扁平结果，树问题才好定位）
        List<String> paths = listPaths(token);
        assertEquals(List.of("/dashboard"), paths, "可见路径集应只含已分配页");
        JsonNode tree = getTree(token);

        assertEquals(1, tree.size(), "只分配一个页面时树应只有一个根目录, got=" + tree);
        assertEquals("/dashboard", tree.get(0).path("path").asText());
        assertEquals(1, tree.get(0).withArray("children").size());
        assertEquals("/dashboard", tree.get(0).path("children").get(0).path("path").asText());
        assertTrue(tree.get(0).path("children").get(0).path("name").asText().contains("首页概览"));
    }

    // ---- helpers ----

    private JsonNode getTree(String token) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<String> resp = restTemplate.exchange("/api/system/users/me/menu-tree", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertEquals(200, resp.getStatusCode().value());
        JsonNode body = objectMapper.readTree(resp.getBody());
        assertEquals(0, body.path("code").asInt());
        return body.path("data");
    }

    private List<String> listPaths(String token) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        ResponseEntity<String> resp = restTemplate.exchange("/api/system/users/me/menus", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        JsonNode body = objectMapper.readTree(resp.getBody());
        return objectMapper.convertValue(body.path("data"),
                objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
    }

    private void collectCPaths(JsonNode nodes, Set<String> out) {
        for (JsonNode n : nodes) {
            if ("C".equals(n.path("type").asText()) && !n.path("path").isMissingNode()) {
                out.add(n.path("path").asText());
            }
            collectCPaths(n.withArray("children"), out);
        }
    }

    private boolean hasParentForAll(JsonNode nodes, Set<Long> presentIds) {
        for (JsonNode n : nodes) {
            long parentId = n.path("parentId").asLong(0L);
            if (parentId != 0L && !presentIds.contains(parentId)) {
                return false;
            }
            Set<Long> next = new HashSet<>(presentIds);
            next.add(n.path("id").asLong());
            if (!hasParentForAll(n.withArray("children"), next)) {
                return false;
            }
        }
        return true;
    }

    private String login(String username, String password) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> resp = restTemplate.exchange("/api/auth/login", HttpMethod.POST,
                new HttpEntity<>(Map.of("username", username, "password", password), headers), Map.class);
        Map<String, Object> data = (Map<String, Object>) resp.getBody().get("data");
        return String.valueOf(data.get("token"));
    }
}
