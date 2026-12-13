package com.energy.iot.protocol;

/**
 * 设备上下文：协议层解耦「报文内容」与「设备身份」。
 *
 * <p>MQTT JSON 报文自带 sn，而 Modbus 帧只有从站地址——统一由传输层
 * （topic / 连接会话）解析身份后经此对象传入，协议实现不重复造身份，
 * 也避免 Modbus 解码器伪造空 sn 的旧问题。productId 供协议层取
 * 物模型寄存器映射等产品级配置（M2.2）。</p>
 *
 * <p>frameStart 用于真实 Modbus 设备：FC03 响应帧本身不含起始寄存器地址，
 * 网关须在 topic 第四段（{@code energy/{sn}/telemetry/{start}}）显式携带。
 * 缺失时按绝对地址解析的协议实现必须拒绝解码，不能猜地址——猜错的代价是
 * 金额计算基于错误遥测。</p>
 *
 * @param sn        设备序列号
 * @param protocol  协议编码（与 device_instance.protocol 对齐）
 * @param siteId    站点ID（可为 null，透传用）
 * @param tenantId  租户ID（可为 null，透传用）
 * @param productId 产品模板ID（可为 null，物模型配置缺失时协议层走内置默认）
 * @param frameStart 本帧 Modbus 寄存器起始地址（真实设备接入必传，可为 null）
 */
public record DeviceContext(String sn, String protocol, Long siteId, Long tenantId,
                            Long productId, Integer frameStart) {

    /**
     * 最小上下文（仅身份，无租户/站点/产品/帧地址信息）。
     *
     * @param sn       设备序列号
     * @param protocol 协议编码
     * @return 上下文
     */
    public static DeviceContext of(String sn, String protocol) {
        return new DeviceContext(sn, protocol, null, null, null, null);
    }

    /**
     * 全量上下文（含产品ID，寄存器映射等产品级配置消费用）。
     */
    public static DeviceContext of(String sn, String protocol, Long siteId, Long tenantId, Long productId) {
        return new DeviceContext(sn, protocol, siteId, tenantId, productId, null);
    }

    /**
     * 带帧起始地址的全量上下文（真实 Modbus 设备经网关上报时使用）。
     */
    public static DeviceContext of(String sn, String protocol, Long siteId, Long tenantId,
                                   Long productId, Integer frameStart) {
        return new DeviceContext(sn, protocol, siteId, tenantId, productId, frameStart);
    }
}
