package com.energy.device.thingmodel;

import lombok.Data;

import java.util.List;

/**
 * 物模型一键导入：物模型 JSON + 两套点位映射一次提交。
 * 用于同类设备批量接入，避免逐条手填寄存器 / 模型点位。
 */
@Data
public class ThingModelImportRequest {

    /** 物模型 JSON（properties/functions/events） */
    private String modelJson;

    /** Modbus 寄存器映射（可为空） */
    private List<ThingRegisterMap> registerMaps;

    /** SunSpec 模型点位映射（可为空） */
    private List<SunSpecPointMap> sunSpecMaps;

    /** 存在不兼容变更或一致性问题时是否强制导入 */
    private boolean force;
}
