package com.energy.alert.service;

import java.util.List;

/**
 * 邮件发送器接口（预留对接位）。
 *
 * <p>当前默认实现 {@link LoggingEmailSender} 只落日志（开发/未配置 SMTP 环境）。
 * 将来接真实 SMTP / 商业邮件 API 时换实现，不改调用方：
 * <ul>
 *   <li>SMTP：spring-boot-starter-mail 的 JavaMailSender，配置 {@code energy.notify.smtp.*}</li>
 *   <li>商业 API（SES/SendGrid/阿里邮件推送）：HTTP 客户端实现本接口</li>
 * </ul>
 * 实现约束：尽力而为——异常自行捕获返回 false，不得外抛阻断告警主链路。</p>
 */
public interface EmailSender {

    /**
     * 发送一封告警通知邮件。
     *
     * @param recipients 收件人地址列表（已通过格式校验）
     * @param subject    主题
     * @param text       正文（纯文本/markdown）
     * @return true=已受理；false=未配置或发送失败（细节见日志）
     */
    boolean send(List<String> recipients, String subject, String text);

    /**
     * 是否已接线真实发送通道（门④major：占位实现必须如实报告）。
     * false 时渠道测试端点会提示「未接线，仅落日志」，dispatch 按尽力口径计数。
     */
    boolean isOperational();
}
