package com.energy.site.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;

/**
 * 站点新增/修改请求。
 */
@Data
public class SiteSaveReq implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 站点ID（新增不必填） */
    private Long id;

    /** 站点名称 */
    @NotBlank(message = "站点名称不能为空")
    private String name;

    /** 类型：factory / evcs / home */
    @NotBlank(message = "站点类型不能为空")
    private String type;

    /** 地址 */
    private String address;

    /** 装机容量（kW） */
    private BigDecimal capacityKw;

    /** 变压器容量（kVA） */
    private BigDecimal transformerKva;

    /** 状态：1启用 0停用 */
    private Integer status;
}
