package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 复审 CC-01：site(tenant_id,name) 部分唯一索引（V84）兜底并发同名双建。
 *
 * <p>应用层 assertNameUnique 是 check-then-act，并发败者静默落第二行（账本注释
 * 自述实际发生过）；V84 索引兜底后败者撞 DuplicateKeyException（saveSite 转 409）。
 * 软删行不占用名字（WHERE deleted=0），可复用。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.database=15", "energy.simulator.enabled=false", "energy.bus.enabled=false",
        "mqtt.enabled=false", "energy.billing.schedule-enabled=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SiteNameUniqueIT extends AbstractIT {

    private static final long SITE_ID_A = 97011L;
    private static final long SITE_ID_B = 97012L;
    private String suffix;
    private String name;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString();
        name = "IT-站点-" + suffix;
        clean();
    }

    @AfterEach
    void cleanUp() {
        clean();
    }

    private void clean() {
        jdbcTemplate.update("DELETE FROM site WHERE id IN (?, ?)", SITE_ID_A, SITE_ID_B);
    }

    private void insertSite(long id, String siteName, int deleted) {
        jdbcTemplate.update(
                "INSERT INTO site (id, tenant_id, name, type, status, deleted, create_time) "
                        + "VALUES (?, 1, ?, 'factory', 1, ?, ?)",
                id, siteName, deleted, Timestamp.valueOf(LocalDateTime.now()));
    }

    @Test
    @DisplayName("同租户同名两行：第二行撞 uk_site_tenant_name（并发败者不再静默双建）")
    void duplicateNameViolatesPartialUniqueIndex() {
        insertSite(SITE_ID_A, name, 0);
        org.springframework.dao.DuplicateKeyException ex = assertThrows(
                org.springframework.dao.DuplicateKeyException.class,
                () -> insertSite(SITE_ID_B, name, 0));
        assertTrue(ex.getMessage().contains("uk_site_tenant_name") || ex.getMessage().toLowerCase().contains("duplicate"),
                "应命中站点名唯一索引: " + ex.getMessage());
    }

    @Test
    @DisplayName("软删行不占用名字：deleted=1 的同名行存在时可再建")
    void softDeletedRowDoesNotBlockName() {
        insertSite(SITE_ID_A, name, 1);
        assertDoesNotThrow(() -> insertSite(SITE_ID_B, name, 0));
    }
}
