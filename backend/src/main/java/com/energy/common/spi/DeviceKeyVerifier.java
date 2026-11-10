package com.energy.common.spi;

/**
 * 设备密钥校验 SPI：HTTP 遥测直连口凭设备 API-Key 认证。
 *
 * <p>接口放 common（汇点模块）：device（遥测入口）与 iot（密钥存储）都依赖
 * common，实现方注入不产生模块环——放 device 会新增 iot→device 依赖边，
 * 被 ArchUnit 冻结守护判为新增环成员。</p>
 */
public interface DeviceKeyVerifier {

    /**
     * 校验明文 Key 有效且确实属于指定 SN 的设备。
     *
     * @param plainKey 明文设备密钥（ak_ 前缀）
     * @param sn       上报设备序列号
     * @return true=Key 有效且归属匹配
     */
    boolean verifyForSn(String plainKey, String sn);
}
