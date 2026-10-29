package com.energy.device.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 产品模板创建/更新请求。
 */
@Data
public class ProductTemplateRequest {

    /** 设备品类：pcs / inverter / meter / charger */
    @NotBlank(message = "category 不能为空")
    private String category;

    /** 产品名称 */
    @NotBlank(message = "name 不能为空")
    private String name;

    /** 厂商 */
    private String manufacturer;

    /** 型号 */
    private String model;

    /** 物模型 JSON 字符串 */
    private String thingModelJson;

    /** 状态：1启用 0停用 */
    private Integer status;
}
