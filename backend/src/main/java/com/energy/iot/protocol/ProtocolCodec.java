package com.energy.iot.protocol;

import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;

import java.util.List;

/**
 * 协议编解码器 SPI（M2.1）：新增协议只需实现本接口并标注 {@code @Component}，
 * {@link ProtocolRegistry} 启动时自动收集注册，零配置接入。
 *
 * <p>与旧 {@code com.energy.device.decoder.ProtocolDecoder} 的区别：
 * 旧 SPI 只覆盖上行 decode（且从未被入站链路真正调用）；本 SPI 补齐下行 encode、
 * 报文校验 validate 与协议版本，形成完整双向契约。旧 SPI 及其实现保留，
 * 新旧并行由 IT 对比保障（见 ProtocolSpiIT）。</p>
 */
public interface ProtocolCodec {

    /**
     * 协议编码，与 device_instance.protocol 字段对齐。
     *
     * @return mqtt / modbus / opcua / dl645 / ...
     */
    String protocolCode();

    /**
     * 协议版本（同一协议多版本共存时路由细化用，如 dl645-1997/2007）。
     *
     * @return 版本号，无多版本需求返回常量
     */
    default String version() {
        return "1.0";
    }

    /**
     * 校验报文完整性（CRC/长度/魔数）。校验失败直接丢弃，不做任何业务处理。
     *
     * @param payload 原始报文
     * @return true 报文合法
     */
    boolean validate(byte[] payload);

    /**
     * 上行解码。一帧报文可含多个指标（如 Modbus 多寄存器响应），故返回列表。
     *
     * <p>SN 不在报文内时（Modbus 帧只有从站地址），以 ctx.sn 为准——
     * 传输层 topic 已携带设备身份，协议层不重复造身份。</p>
     *
     * @param payload 原始报文
     * @param ctx     设备上下文（sn/protocol/siteId/tenantId）
     * @return 解码出的遥测帧列表，空列表表示无有效数据
     * @throws com.energy.common.exception.BusinessException 报文无法解析
     */
    List<TelemetryFrame> decode(byte[] payload, DeviceContext ctx);

    /**
     * 下行命令编码为协议报文。
     *
     * @param cmd 命令帧
     * @return 协议报文字节
     */
    byte[] encode(CommandFrame cmd);
}
