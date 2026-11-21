package com.energy.alert.service;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.http.HttpClient;

/**
 * 渠道发送器注册表：dingtalk/feishu 的 {@link ChannelSender} bean。
 *
 * <p>ImRobotChannelSender 一个类覆盖三个 IM 协议；wechat_work 走组件扫描默认实例，
 * dingtalk/feishu 由本注册表显式注册；email/webhook 各自 @Component。
 * type→sender 的映射由 AlertChannelService 注入 List 后自建（门④blocker：
 * Map bean 不会被 Map 注入点消费——Spring 按 bean 名作 key）。</p>
 */
@Configuration(proxyBeanMethods = false)
public class AlertChannelSenderRegistry {

    /** 禁用重定向：重定向可把已校验的公网地址引到内网，绕过守卫（与 AlertChannelService 口径一致） */
    @Bean
    HttpClient alertHttpClient() {
        return HttpClient.newBuilder()
                .connectTimeout(java.time.Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Bean
    ChannelSender dingtalkSender(HttpClient alertHttpClient, ObjectMapper objectMapper) {
        return new ImRobotChannelSender(alertHttpClient, objectMapper, "dingtalk");
    }

    @Bean
    ChannelSender feishuSender(HttpClient alertHttpClient, ObjectMapper objectMapper) {
        return new ImRobotChannelSender(alertHttpClient, objectMapper, "feishu");
    }
}
