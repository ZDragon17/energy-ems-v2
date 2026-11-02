package com.energy.common.spi;

/**
 * 设备密钥管理 SPI：报废/注销设备时吊销其全部生效密钥。
 *
 * <p>接口放 common（汇点模块）：device（生命周期）与 iot（密钥存储）都依赖 common，
 * 实现方 iot.auth 注入不产生模块环（同 {@link DeviceKeyVerifier} 的设计动机）。
 * 报废落库在 device.lifecycle，若直接调 iot.auth 的 mapper 会新增 device→iot 依赖边，
 * 与既有 iot→device 边构成新环，被 ArchUnit 冻结守护拦截。</p>
 */
public interface DeviceKeyAdmin {

    /**
     * 吊销某设备全部 active 密钥（报废终态时调用）。
     *
     * @param deviceId 设备ID
     * @return 吊销的密钥数量（无生效密钥返回 0）
     */
    int revokeActiveKeysForDevice(Long deviceId);
}
