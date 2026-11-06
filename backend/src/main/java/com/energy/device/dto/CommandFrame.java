package com.energy.device.dto;

import java.util.Map;

/**
 * 下行命令帧：与传输无关的统一命令抽象。
 *
 * <p>DeviceCommandService 组装此帧后交 {@link com.energy.device.service.CommandEncoder}
 * 生成协议报文，再由传输层（MQTT/串口网关）发出——命令语义与传输解耦。
 * 帧类型下沉 device 域：协议内核（iot）实现编码时引用本值对象，
 * 命令下发方（device 域）只依赖自身域接口 {@link CommandEncoder}，
 * 保证依赖方向为 device ← iot（协议内核依赖领域模型，而非反向）。</p>
 *
 * @param sn           目标设备序列号
 * @param functionCode 功能码（业务语义，如 setChargePower；Modbus 设备即指标名）
 * @param params       参数（可为 null）
 * @param requestId    请求ID（幂等/关联响应，可为 null）
 * @param productId    产品模板ID（Modbus 按物模型寄存器映射编码用，可为 null）
 */
public record CommandFrame(String sn, String functionCode, Map<String, Object> params,
                           String requestId, Long productId) {
}
