package com.energy.device.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * 设备实例创建/更新请求。
 */
@Data
public class DeviceInstanceRequest {

    /** 所属站点ID */
    @NotNull(message = "siteId 不能为空")
    private Long siteId;

    /** 产品模板ID */
    @NotNull(message = "productId 不能为空")
    private Long productId;

    /** 设备序列号 */
    @NotBlank(message = "sn 不能为空")
    private String sn;

    /** 设备名称 */
    @NotBlank(message = "name 不能为空")
    private String name;

    /** 通信协议：必须是 ProtocolRegistry 已注册协议（modbus / mqtt / iec104）；null 时创建端回落 mqtt */
    @Pattern(regexp = "^(modbus|mqtt|iec104)$", message = "不支持的通信协议: 仅支持 modbus/mqtt/iec104")
    private String protocol;
}
