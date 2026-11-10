package com.energy.device.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 设备模块调度开关：开启 @Scheduled 支持。
 */
@Configuration
@EnableScheduling
public class DeviceSchedulingConfig {
}
