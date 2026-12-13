package com.energy.device.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 产品模板创建/更新请求。
 */
@Data
public class ProductTemplateRequest {

    /** 设备类型外键（device_type.id，V65 维度化；category 由服务层反解盖章） */
    private Long typeId;

    /** 设备品类 code（兼容旧调用：typeId 缺省时按此值反查类型；服务层联动校验） */
    @NotBlank(message = "category 不能为空")
    private String category;

    /** 产品名称 */
    @NotBlank(message = "name 不能为空")
    private String name;

    /** 厂商外键（manufacturer.id，V65 维度化；manufacturer 由服务层反解盖章） */
    private Long manufacturerId;

    /** 厂商名（兼容旧调用展示；服务层以 manufacturerId 反解为准） */
    private String manufacturer;

    /** 型号 */
    private String model;

    /** 物模型 JSON 字符串 */
    private String thingModelJson;

    /** 状态：1启用 0停用 */
    private Integer status;
}
