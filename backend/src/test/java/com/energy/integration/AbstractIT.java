package com.energy.integration;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.stp.StpInterface;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;

/**
 * 集成测试基类：Zonky 进程内真实 PostgreSQL + 本机 Redis（localhost:6379，密码取环境变量 REDIS_PASSWORD）。
 *
 * <p>原实现依赖 Testcontainers（需 Docker）。本机无 Docker，改用 Zonky embedded-postgres：
 * 进程内起真实 PG 16 二进制，Flyway 照常执行建表。Redis 复用本机已运行实例，
 * 测试写 key 时带 IT- 前缀以便区分。</p>
 *
 * <p>外部依赖（MQTT / RocketMQ）均为懒连接 / 自动重连，不会阻塞 Spring 启动。</p>
 */
@AutoConfigureTestRestTemplate
public abstract class AbstractIT {

    /** 进程内 PG 实例（静态单例：@DynamicPropertySource 求值早于 @BeforeAll，必须类加载即起） */
    protected static final EmbeddedPostgres POSTGRES = startPg();

    private static EmbeddedPostgres startPg() {
        try {
            return EmbeddedPostgres.builder().start();
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * 把 Zonky PG 连接信息注册进 Spring 环境。
     *
     * @param registry 属性注册器
     */
    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
        registry.add("spring.datasource.username", () -> "postgres");
        registry.add("spring.datasource.password", () -> "postgres");
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");

        // Redis：复用本机实例，密码走环境变量 REDIS_PASSWORD（application-dev.yml 同名占位）
        // 无本机 Redis 的环境可设 REDIS_HOST 等环境变量指向测试实例
    }

    /** HTTP 客户端，子类直接注入使用 */
    @Autowired
    protected TestRestTemplate restTemplate;

    /** 直接操作数据库（断言落库情况 / 预置数据） */
    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    private SaTokenConfig saTokenConfig;
    @Autowired
    private SaTokenDao saTokenDao;
    @Autowired
    private StpInterface stpInterface;

    @BeforeEach
    void bindSaTokenToCurrentContext() {
        // Spring 暂停离开的测试上下文。Sa-Token 的静态组件需要重新绑定到当前上下文。
        SaManager.setConfig(saTokenConfig);
        if (SaManager.getSaTokenDao() != saTokenDao) {
            SaManager.setSaTokenDao(saTokenDao);
        }
        SaManager.setStpInterface(stpInterface);
    }
}
