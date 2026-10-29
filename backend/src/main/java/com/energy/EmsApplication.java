package com.energy;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 工商业能源管理系统启动类。
 *
 * <p>模块化三层架构：按领域分包（system/site/device/tariff/billing/alert/revenue/vpp/common），
 * 模块之间只通过 Service 接口调用。</p>
 */
@SpringBootApplication
@MapperScan("com.**.mapper")
public class EmsApplication {

    /**
     * 主入口。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(EmsApplication.class, args);
    }
}
