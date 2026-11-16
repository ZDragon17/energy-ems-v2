package com.energy.common.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 启动完成后打印一次摘要：把散落在框架日志里的关键信息（端口、库、依赖、入口地址）收拢到一处，
 * 便于确认"连的是哪个环境"。仅读配置，不探测连接（连接失败由各组件自身日志/健康检查暴露）。
 */
@Component
public class StartupSummary {

    private static final Logger log = LoggerFactory.getLogger(StartupSummary.class);

    private final Environment env;

    public StartupSummary(Environment env) {
        this.env = env;
    }

    @EventListener
    public void onReady(ApplicationReadyEvent event) {
        String port = env.getProperty("local.server.port", env.getProperty("server.port", "8080"));
        String base = "http://localhost:" + port;
        String dbUrl = env.getProperty("spring.datasource.url", "-");
        int query = dbUrl.indexOf('?');
        if (query > 0) {
            dbUrl = dbUrl.substring(0, query);
        }
        String doc = "/doc.html";
        String profiles = String.join(",", env.getActiveProfiles());

        log.info("""

                ======== 源枢 EMS 启动完成 ({}s) ========
                  profile   : {}
                  地址      : {}   文档 {}{}   健康 {}/actuator/health
                  数据库    : {} (user={})
                  Redis     : {}:{}
                  MQTT      : {}   遥测模拟器: {}
                =========================================""",
                String.format("%.1f", event.getTimeTaken().toMillis() / 1000.0),
                profiles.isEmpty() ? "default" : profiles,
                base, base, doc, base,
                dbUrl, env.getProperty("spring.datasource.username", "-"),
                env.getProperty("spring.data.redis.host", "localhost"),
                env.getProperty("spring.data.redis.port", "6379"),
                env.getProperty("mqtt.enabled", "false"),
                env.getProperty("energy.simulator.enabled", "false"));
    }
}
