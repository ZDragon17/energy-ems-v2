package com.energy.integration;

import com.energy.alert.dto.AlertChannelRequest;
import com.energy.alert.service.AlertChannelService;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Service and database contracts after V78. V78MigrationIT covers backfill on existing rows. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("it")
class AlertChannelTypeIT extends AbstractIT {
    private static final long TENANT = 1L;

    @Autowired
    private AlertChannelService channelService;
    private String channelName;

    @BeforeEach
    void context() {
        TenantContext.setTenantId(TENANT);
        channelName = "it-channel-" + UUID.randomUUID();
    }

    @AfterEach
    void cleanup() {
        try {
            jdbcTemplate.update("DELETE FROM alert_channel WHERE tenant_id = ? AND name = ?", TENANT, channelName);
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void newlyInsertedLegacyShapeDefaultsToWebhook() {
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO alert_channel(tenant_id, name, url, min_level, enabled)
                VALUES (?, ?, 'https://example.com/hook', 'important', 1) RETURNING id
                """, Long.class, TENANT, channelName);
        assertEquals("webhook", jdbcTemplate.queryForObject(
                "SELECT type FROM alert_channel WHERE id = ?", String.class, id));
    }

    @Test
    void typeWhitelistRejectsUnknown() {
        var error = assertThrows(BusinessException.class,
                () -> channelService.create(request("unknown-test", "{}")));
        assertEquals(400, error.getCode());
        assertTrue(error.getMessage().contains("渠道类型"));
    }

    @Test
    void emailRequiresValidRecipients() {
        var error = assertThrows(BusinessException.class,
                () -> channelService.create(request("email", "{\"recipients\":[\"not-an-email\"]}")));
        assertEquals(400, error.getCode());
        assertTrue(error.getMessage().contains("收件人"));
    }

    @Test
    void dingtalkChannelPersistsWithMaskedUrl() {
        var request = request("dingtalk", "{}");
        request.setSecret("fixture-secret");
        var channel = channelService.create(request);
        assertEquals("dingtalk", channel.type());
        assertTrue(channel.secretSet());
        assertTrue(channel.url().contains("不回显"));
        assertEquals("dingtalk", jdbcTemplate.queryForObject(
                "SELECT type FROM alert_channel WHERE id = ?", String.class, channel.id()));
    }

    @Test
    void rejectsInvalidConfigBeforeInsert() {
        var error = assertThrows(BusinessException.class,
                () -> channelService.create(request("email", "{}{}")));
        assertEquals(400, error.getCode());
        assertTrue(error.getMessage().contains("JSON 对象"));
    }

    // ==================== 同类型编辑 / 类型变更的安全语义 ====================

    @Test
    void sameTypeEditWithBlankUrlKeepsExistingAddress() {
        var channel = channelService.create(request("dingtalk", "{}"));
        String storedUrl = jdbcTemplate.queryForObject(
                "SELECT url FROM alert_channel WHERE id = ?", String.class, channel.id());

        // 前端把 masked url 原样带回表单提交 → 请求 url 为空白；不得覆盖真实地址
        var edit = request("dingtalk", "{}");
        edit.setUrl("  ");
        var updated = channelService.update(channel.id(), edit);
        assertEquals(storedUrl, jdbcTemplate.queryForObject(
                "SELECT url FROM alert_channel WHERE id = ?", String.class, channel.id()),
                "同类型空白 url 编辑不得覆盖真实 robot 地址");
        assertTrue(updated.url().contains("不回显"), "回显仍是 masked");
    }

    @Test
    void sameTypeEditWithMaskedPlaceholderKeepsExistingAddress() {
        var channel = channelService.create(request("wechat_work", "{}"));
        String storedUrl = jdbcTemplate.queryForObject(
                "SELECT url FROM alert_channel WHERE id = ?", String.class, channel.id());

        // 前端把 masked 文案原样提交（「已配置（含凭据，不回显）」），等同空白处理
        var edit = request("wechat_work", "{}");
        edit.setUrl("已配置（含凭据，不回显）");
        channelService.update(channel.id(), edit);
        assertEquals(storedUrl, jdbcTemplate.queryForObject(
                "SELECT url FROM alert_channel WHERE id = ?", String.class, channel.id()),
                "masked 占位文案不得当地址存库");
    }

    @Test
    void typeChangeWithoutSecretClearsOldSecret() {
        var request = request("dingtalk", "{}");
        request.setSecret("dingtalk-sign-secret");
        var channel = channelService.create(request);
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT secret IS NOT NULL FROM alert_channel WHERE id = ?", Boolean.class, channel.id()));

        // 换目标类型（dingtalk→feishu）且未提供新 secret：旧凭据不得带到新目标
        var edit = request("feishu", "{}");
        edit.setUrl("https://open.feishu.cn/open-apis/bot/v2/hook/it-fixture");
        channelService.update(channel.id(), edit);
        assertEquals("feishu", jdbcTemplate.queryForObject(
                "SELECT type FROM alert_channel WHERE id = ?", String.class, channel.id()));
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT secret IS NULL FROM alert_channel WHERE id = ?", Boolean.class, channel.id()),
                "类型变更未提供新 secret 时不得沿用旧凭据");
    }

    @Test
    void rejectedTargetChangePreservesOriginalChannelAndSecret() {
        var original = request("dingtalk", "{\"label\":\"original\"}");
        original.setSecret("fixture-secret");
        var channel = channelService.create(original);
        String takenName = channelName + "-taken";
        try {
            jdbcTemplate.update("""
                    INSERT INTO alert_channel(tenant_id, name, url, min_level, enabled)
                    VALUES (?, ?, 'https://example.com/hook', 'important', 1)
                    """, TENANT, takenName);
            String select = """
                    SELECT name, type, url, config::text, update_time, (secret = ?) AS same_secret
                    FROM alert_channel WHERE id = ?
                    """;
            var before = jdbcTemplate.queryForMap(select, original.getSecret(), channel.id());
            assertEquals(Boolean.TRUE, before.get("same_secret"));

            var edit = request("email", "{\"recipients\":[\"ops@example.invalid\"]}");
            edit.setName(takenName);
            var error = assertThrows(BusinessException.class, () -> channelService.update(channel.id(), edit));
            assertEquals(409, error.getCode());
            assertTrue(error.getMessage().startsWith("同名通知渠道已存在"));
            assertEquals(before, jdbcTemplate.queryForMap(select, original.getSecret(), channel.id()));
        } finally {
            jdbcTemplate.update("DELETE FROM alert_channel WHERE tenant_id = ? AND name = ?", TENANT, takenName);
        }
    }

    @Test
    void typeChangeWithExplicitSecretKeepsProvidedSecret() {
        var request = request("dingtalk", "{}");
        request.setSecret("old-secret");
        var channel = channelService.create(request);

        var edit = request("feishu", "{}");
        edit.setUrl("https://open.feishu.cn/open-apis/bot/v2/hook/it-fixture");
        edit.setSecret("new-secret");
        channelService.update(channel.id(), edit);
        assertEquals("new-secret", jdbcTemplate.queryForObject(
                "SELECT secret FROM alert_channel WHERE id = ?", String.class, channel.id()),
                "显式提供的新 secret 正常落库");
    }

    @Test
    void updateStampsUpdateTimeForCommissioningFingerprint() {
        var channel = channelService.create(request("webhook", "{}"));
        jdbcTemplate.update("UPDATE alert_channel SET update_time = now() - interval '2 hours' WHERE id = ?",
                channel.id());
        java.time.LocalDateTime before = jdbcTemplate.queryForObject(
                "SELECT update_time FROM alert_channel WHERE id = ?", java.time.LocalDateTime.class, channel.id());

        channelService.update(channel.id(), request("webhook", "{}"));

        java.time.LocalDateTime after = jdbcTemplate.queryForObject(
                "SELECT update_time FROM alert_channel WHERE id = ?", java.time.LocalDateTime.class, channel.id());
        assertTrue(after.isAfter(before), "成功更新必须显式推进 update_time（投运指纹追踪渠道编辑）");
    }

    @Test
    void sameTypeUrlChangeWithoutSecretClearsOldSecret() {
        // 机器人地址本身含密钥：同类型换新地址 = 换目标，旧 secret 不得带到新目标
        var request = request("dingtalk", "{}");
        request.setSecret("old-target-secret");
        var channel = channelService.create(request);

        var edit = request("dingtalk", "{}");
        edit.setUrl("https://oapi.dingtalk.com/robot/send?access_token=new-target-token");
        channelService.update(channel.id(), edit);
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT secret IS NULL FROM alert_channel WHERE id = ?", Boolean.class, channel.id()),
                "同类型换 URL 未提供新 secret 时不得沿用旧凭据");
    }

    @Test
    void sameTypeEditWithoutTargetChangeKeepsSecret() {
        var request = request("dingtalk", "{}");
        request.setSecret("keep-me");
        var channel = channelService.create(request);

        // 留空地址 = 保留现有地址（目标没换），blank = keep 语义仍然成立
        var edit = request("dingtalk", "{}");
        edit.setUrl("  ");
        channelService.update(channel.id(), edit);
        assertEquals("keep-me", jdbcTemplate.queryForObject(
                "SELECT secret FROM alert_channel WHERE id = ?", String.class, channel.id()),
                "目标未变化时留空 secret 应保持原密钥");
    }

    // ==================== VO config 白名单回显 / email config 保留语义 ====================

    @Test
    void voEchoesOnlyWhitelistedConfigKeys() {
        // email 渠道：recipients 是产品预期的回显键；自定义/历史遗留键不外传
        var request = request("email", "{\"recipients\":[\"ops@example.com\"],\"legacy_secret\":\"drop-me\"}");
        var channel = channelService.create(request);
        assertTrue(channel.config().contains("ops@example.com"), "recipients 应回显");
        assertTrue(!channel.config().contains("legacy_secret") && !channel.config().contains("drop-me"),
                "未知 config 键不得回显: " + channel.config());
    }

    @Test
    void voNeverEchoesNonEmailConfig() {
        var request = request("dingtalk", "{\"custom_key\":\"custom-value\"}");
        var channel = channelService.create(request);
        assertTrue(channel.config() == null, "非 email 类型不回显 config: " + channel.config());
    }

    @Test
    void emailEditWithBlankConfigKeepsStoredConfig() {
        var request = request("email", "{\"recipients\":[\"ops@example.com\"],\"extra\":\"keep\"}");
        var channel = channelService.create(request);
        String stored = jdbcTemplate.queryForObject(
                "SELECT config::text FROM alert_channel WHERE id = ?", String.class, channel.id());

        // 前端只拿得到白名单投影；config 留空的同类型编辑视为「保留现有 config」，
        // 未知键（extra）不丢
        var edit = request("email", "");
        var updated = channelService.update(channel.id(), edit);
        String after = jdbcTemplate.queryForObject(
                "SELECT config::text FROM alert_channel WHERE id = ?", String.class, channel.id());
        assertTrue(after.contains("extra"), "保留语义不得丢未知键: " + after);
        assertTrue(after.contains("ops@example.com"), "保留语义不得丢收件人");
        assertTrue(updated.config().contains("ops@example.com"), "回显收件人正常");
    }

    @Test
    void emailEditWithExplicitConfigOverwrites() {
        var request = request("email", "{\"recipients\":[\"old@example.com\"]}");
        var channel = channelService.create(request);

        var edit = request("email", "{\"recipients\":[\"new@example.com\"]}");
        var updated = channelService.update(channel.id(), edit);
        assertTrue(jdbcTemplate.queryForObject(
                "SELECT config::text FROM alert_channel WHERE id = ?", String.class, channel.id())
                .contains("new@example.com"), "显式 config 覆盖存储值");
        assertTrue(updated.config().contains("new@example.com"));
    }

    private AlertChannelRequest request(String type, String config) {
        var request = new AlertChannelRequest();
        request.setName(channelName);
        request.setType(type);
        request.setConfig(config);
        request.setUrl("https://example.com/hook");
        return request;
    }
}
