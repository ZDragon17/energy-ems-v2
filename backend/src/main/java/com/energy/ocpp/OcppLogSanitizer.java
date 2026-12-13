package com.energy.ocpp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * OCPP 日志/错误文案脱敏工具。
 *
 * <p>明文设备 Key 只允许出现在握手请求头与 {@code DeviceApiKeyService.verify} 入参，
 * 任何日志、异常 message、CALLERROR description、receipt 都必须经本类处理。</p>
 */
public final class OcppLogSanitizer {

    /** 匹配 {@code ak_} 开头的明文密钥（密钥体至少 2 位）。 */
    private static final Pattern KEY_PATTERN = Pattern.compile("ak_[A-Za-z0-9]{2,}");

    private OcppLogSanitizer() {
    }

    /**
     * 只保留前缀与后 4 位：{@code ak_xxxxxxxxabcd -> ak_****abcd}。
     *
     * @param key 明文密钥，可为 null
     * @return 脱敏后的密钥摘要
     */
    public static String maskKey(String key) {
        if (key == null || key.isBlank()) {
            return "";
        }
        String trimmed = key.trim();
        if (trimmed.length() <= 3) {
            return "ak_****";
        }
        String tail = trimmed.substring(Math.max(3, trimmed.length() - 4));
        return "ak_****" + tail;
    }

    /**
     * 替换文本中出现的所有明文 Key；用于异常 message 与错误响应描述。
     *
     * @param text 原始文本，可为 null
     * @return 不含明文 Key 的文本
     */
    public static String sanitize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return KEY_PATTERN.matcher(text).replaceAll(match -> maskKey(match.group()));
    }

    /**
     * 脱敏 + 截断，控制日志与 CALLERROR 描述长度。
     *
     * @param text 原始文本，可为 null
     * @param max  最大长度
     * @return 脱敏且截断的文本
     */
    public static String excerpt(String text, int max) {
        String safe = sanitize(text);
        int limit = Math.max(1, max);
        return safe.length() <= limit ? safe : safe.substring(0, limit) + "...";
    }

    /**
     * chargePointId 日志展示：只保留允许字符，防日志注入。
     *
     * @param chargePointId 桩编号，可为 null
     * @return 安全的桩编号
     */
    public static String cpId(String chargePointId) {
        if (chargePointId == null) {
            return "";
        }
        return chargePointId.replaceAll("[^A-Za-z0-9_.\\-]", "_");
    }

    /**
     * 内容摘要（不落原文）：用于 SecurityEvent/NotifyReport 等大帧审计日志。
     *
     * @param content 原始内容，可为 null
     * @return SHA-256 前 16 位十六进制，空内容返回 "empty"
     */
    public static String digest(String content) {
        if (content == null || content.isEmpty()) {
            return "empty";
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
