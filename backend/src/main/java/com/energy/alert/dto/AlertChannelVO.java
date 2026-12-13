package com.energy.alert.dto;

import com.energy.alert.entity.AlertChannel;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * 告警通知渠道对外视图：密钥不回显，只告知是否已设置。
 *
 * <p>config 只回显白名单键：email 渠道回显 {@code recipients}（租户管理员在浏览器
 * 预填收件人是产品预期，收件人不是凭据）；其余一切键（含自定义/历史遗留的可能涉密
 * 值）一律不外传——{@code config} 字段对外仅输出该白名单投影，渠道真实 config 仍
 * 原样存库、服务端侧完整可用。</p>
 */
public record AlertChannelVO(Long id, String name, String type, String config, String url, boolean secretSet,
                             String minLevel, Integer enabled) {

    private static final ObjectMapper CONFIG_MAPPER = new ObjectMapper();

    public static AlertChannelVO of(AlertChannel c) {
        return new AlertChannelVO(c.getId(), c.getName(),
                c.getType() == null ? "webhook" : c.getType(), echoConfig(c),
                maskUrl(c.getType(), c.getUrl()),
                c.getSecret() != null && !c.getSecret().isBlank(), c.getMinLevel(), c.getEnabled());
    }

    /**
     * config 对外投影：仅 email 的 {@code recipients} 识别键原样回显；未知/自定义键
     * 不外传（历史 config 可能含误存密钥）。解析失败一律回 null（宁可前端少预填，
     * 不冒外泄风险）。
     */
    static String echoConfig(AlertChannel c) {
        if (c.getConfig() == null || c.getConfig().isBlank()) {
            return null;
        }
        String type = c.getType() == null ? "webhook" : c.getType();
        if (!"email".equals(type)) {
            return null;
        }
        try {
            JsonNode root = CONFIG_MAPPER.readTree(c.getConfig());
            JsonNode recipients = root.get("recipients");
            if (recipients == null || !recipients.isArray() || recipients.isEmpty()) {
                return null;
            }
            List<String> values = new ArrayList<>();
            recipients.forEach(n -> {
                if (n.isTextual()) {
                    values.add(n.asText());
                }
            });
            if (values.isEmpty()) {
                return null;
            }
            return CONFIG_MAPPER.writeValueAsString(
                    CONFIG_MAPPER.createObjectNode().set("recipients", CONFIG_MAPPER.valueToTree(values)));
        } catch (Exception parseFailure) {
            return null;
        }
    }

    /**
     * IM 机器人 webhook URL 本身即凭据（企微 key / 钉钉 access_token / 飞书 hook id），
     * 列表/详情回显时脱敏为「已配置」（门④minor：防凭据经管理端面外泄）；其余类型原样。
     */
    static String maskUrl(String type, String url) {
        if (url == null || url.isBlank() || url.equals("-")) {
            return url;
        }
        return switch (type == null ? "webhook" : type) {
            case "wechat_work", "dingtalk", "feishu" -> "已配置（含凭据，不回显）";
            default -> url;
        };
    }
}
