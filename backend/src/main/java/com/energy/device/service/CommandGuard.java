package com.energy.device.service;

import java.util.Map;

/**
 * 命令下发守卫 SPI（依赖反转，消解 device→enterprise 环）。
 *
 * <p>device 域在下发命令前调用本接口做安全联锁判定；判定实现在 enterprise 域
 * （领域模型里的联锁条件与设备能力上下文）。未装配实现时按「无联锁」放行，
 * 保持既有下发链路行为不变。</p>
 */
public interface CommandGuard {

    /**
     * 下发前的安全判定；不满足联锁时抛业务异常阻断下发。
     *
     * @param siteId   站点
     * @param deviceId 目标设备
     * @param context  设备基础上下文（状态、SN 等）
     */
    void requireAllowed(Long siteId, Long deviceId, Map<String, Object> context);
}
