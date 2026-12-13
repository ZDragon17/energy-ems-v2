package com.energy.device.thingmodel;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 物模型指标 → Modbus 寄存器映射（M2.2）：替换 ModbusRtuCodec 内置占位映射。
 */
@Data
@TableName("thing_register_map")
public class ThingRegisterMap {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 产品模板ID */
    private Long productId;

    /** 点位映射版本（与 thing_model_version.version_no 对齐；空=落当前版本） */
    private Integer versionNo;

    /** 指标名（与物模型 property 的 metric 对齐） */
    private String metric;

    /** 起始寄存器地址（如 40001，每指标占 2 寄存器） */
    private Integer registerAddr;

    /** holding / input */
    private String registerType;

    /** 协议值 × 10^-scale = 业务值 */
    private Integer scale;

    private LocalDateTime createTime;
}
