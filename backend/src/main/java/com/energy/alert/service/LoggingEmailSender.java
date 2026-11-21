package com.energy.alert.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 默认邮件发送器：落日志，不真发。
 *
 * <p>SMTP 未接线前的占位实现——日志行带 {@code event=notify.email.logged}，
 * 且 {@link #isOperational()} 恒 false、{@link #send} 恒返回 false：管理员配置邮件渠道后
 * 「测试」端点与 dispatch 计数都会如实反映「未接线」，不会误报成功。
 * {@code energy.notify.smtp.host} 配置齐全时启动 WARN 提示接线。</p>
 */
@Slf4j
@Component
public class LoggingEmailSender implements EmailSender {

    private final boolean smtpConfigured;

    public LoggingEmailSender(@Value("${energy.notify.smtp.host:}") String smtpHost) {
        this.smtpConfigured = smtpHost != null && !smtpHost.isBlank();
        if (this.smtpConfigured) {
            log.warn("event=notify.email.unwired 已配置 energy.notify.smtp.host 但 SMTP 发送器未接线，邮件渠道当前仅落日志");
        }
    }

    @Override
    public boolean send(List<String> recipients, String subject, String text) {
        log.info("event=notify.email.logged to={} subject={} bodyChars={}",
                recipients.size(), subject, text == null ? 0 : text.length());
        return false;
    }

    @Override
    public boolean isOperational() {
        return false;
    }

    public boolean isSmtpConfigured() {
        return smtpConfigured;
    }
}
