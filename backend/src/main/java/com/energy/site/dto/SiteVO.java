package com.energy.site.dto;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 站点视图对象。
 */
@Data
public class SiteVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 站点ID */
    private Long id;

    /** 所属租户ID（平台超管按客户筛选/展示用） */
    private Long tenantId;

    /** 站点名称 */
    private String name;

    /** 类型：factory / evcs / home */
    private String type;

    /** 地址 */
    private String address;

    /** 装机容量（kW） */
    private BigDecimal capacityKw;

    /** 变压器容量（kVA） */
    private BigDecimal transformerKva;

    /** 初始投资额（元；空=未配置） */
    private BigDecimal initialInvestment;

    /** 光伏装机容量（kW；空=未配置） */
    private BigDecimal pvCapacityKw;

    /** 储能额定功率（kW；空=未配置） */
    private BigDecimal storagePowerKw;

    /** 状态：1启用 0停用 */
    private Integer status;

    /** 创建时间 */
    private LocalDateTime createTime;
}
