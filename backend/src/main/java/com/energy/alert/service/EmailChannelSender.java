package com.energy.alert.service;

import com.energy.alert.entity.AlertChannel;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 邮件渠道发送器：收件人列表存 channel.config（JSONB {@code {"recipients":[..]}}）。
 *
 * <p>目标非 HTTP，uri 参数恒为 null；真实发送委托 {@link EmailSender} 接口
 * （当前唯一实现 LoggingEmailSender 落日志并如实报告未接线；SMTP 实现接入后
 * 以 @Primary/@ConditionalOnMissingBean 替换，调用方零改动——门④major：接口
 * 不得泄漏具体实现给调用方）。</p>
 */
@Component
public class EmailChannelSender implements ChannelSender {

    private static final int MAX_RECIPIENTS = 20;
    private static final java.util.regex.Pattern EMAIL =
            java.util.regex.Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final EmailSender emailSender;
    private final ObjectMapper objectMapper;

    public EmailChannelSender(EmailSender emailSender, ObjectMapper objectMapper) {
        this.emailSender = emailSender;
        this.objectMapper = objectMapper;
    }

    @Override
    public String type() {
        return "email";
    }

    @Override
    public Map<String, Object> send(AlertChannel channel, URI uri, String text, Map<String, Object> fields) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            List<String> recipients = recipients(channel);
            boolean ok = emailSender.send(recipients, "能源平台告警通知", text);
            result.put("ok", ok);
            result.put("status", null);
            result.put("message", ok ? "已受理（收件人 " + recipients.size() + " 人）"
                    : emailSender.isOperational() ? "发送失败（见日志）" : "SMTP 未接线，仅落日志（收件人 " + recipients.size() + " 人）");
        } catch (Exception e) {
            result.put("ok", false);
            result.put("status", null);
            result.put("message", e.getMessage() != null ? e.getMessage() : "收件人配置非法");
        }
        return result;
    }

    /** 解析并校验收件人；配置非法抛 IllegalArgumentException（保存时与发送时都会被捕获） */
    public List<String> recipients(AlertChannel channel) {
        List<String> out = new ArrayList<>();
        try {
            JsonNode node = channel.getConfig() == null ? null : objectMapper.readTree(channel.getConfig());
            if (node != null && node.has("recipients")) {
                for (JsonNode r : node.path("recipients")) {
                    if (r.isTextual()) out.add(r.asText().trim());
                }
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("config.recipients 不是合法 JSON");
        }
        out = out.stream().filter(a -> !a.isEmpty()).distinct().toList();
        if (out.isEmpty()) {
            throw new IllegalArgumentException("config.recipients 至少 1 个收件人");
        }
        if (out.size() > MAX_RECIPIENTS) {
            throw new IllegalArgumentException("收件人最多 " + MAX_RECIPIENTS + " 人");
        }
        for (String a : out) {
            if (!EMAIL.matcher(a).matches()) {
                throw new IllegalArgumentException("收件人地址非法: " + a);
            }
        }
        return out;
    }
}
