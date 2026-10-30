package com.energy.iot.protocol;

/**
 * 设备上下文：协议层解耦「报文内容」与「设备身份」。
 *
 * <p>MQTT JSON 报文自带 sn，而 Modbus 帧只有从站地址——统一由传输层
 * （topic / 连接会话）解析身份后经此对象传入，协议实现不重复造身份，
 * 也避免 Modbus 解码器伪造空 sn 的旧问题。</p>
 *
 * @param sn       设备序列号
 * @param protocol 协议编码（与 device_instance.protocol 对齐）
 * @param siteId   站点ID（可为 null，透传用）
 * @param tenantId 租户ID（可为 null，透传用）
 */
public record DeviceContext(String sn, String protocol, Long siteId, Long tenantId) {

    /**
     * 最小上下文（仅身份，无租户/站点信息）。
     *
     * @param sn 设备序列号
     * @param protocol 协议编码
     * @return 上下文
     */
    public static DeviceContext of(String sn, String protocol) {
        return new DeviceContext(sn, protocol, null, null);
    }
}
