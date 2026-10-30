package com.energy.iot.protocol;

/**
 * 设备上下文：协议层解耦「报文内容」与「设备身份」。
 *
 * <p>MQTT JSON 报文自带 sn，而 Modbus 帧只有从站地址——统一由传输层
 * （topic / 连接会话）解析身份后经此对象传入，协议实现不重复造身份，
 * 也避免 Modbus 解码器伪造空 sn 的旧问题。productId 供协议层取
 * 物模型寄存器映射等产品级配置（M2.2）。</p>
 *
 * @param sn        设备序列号
 * @param protocol  协议编码（与 device_instance.protocol 对齐）
 * @param siteId    站点ID（可为 null，透传用）
 * @param tenantId  租户ID（可为 null，透传用）
 * @param productId 产品模板ID（可为 null，物模型配置缺失时协议层走内置默认）
 */
public record DeviceContext(String sn, String protocol, Long siteId, Long tenantId, Long productId) {

    /**
     * 最小上下文（仅身份，无租户/站点/产品信息）。
     *
     * @param sn 设备序列号
     * @param protocol 协议编码
     * @return 上下文
     */
    public static DeviceContext of(String sn, String protocol) {
        return new DeviceContext(sn, protocol, null, null, null);
    }

    /**
     * 全量上下文（含产品ID，寄存器映射等产品级配置消费用）。
     */
    public static DeviceContext of(String sn, String protocol, Long siteId, Long tenantId, Long productId) {
        return new DeviceContext(sn, protocol, siteId, tenantId, productId);
    }
}
