package com.energy.device.thingmodel;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 物模型版本快照（M2.2）：产品物模型发布即全量快照，历史版本只读可回看。
 */
@Data
@TableName("thing_model_version")
public class ThingModelVersion {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 产品模板ID */
    private Long productId;

    /** 产品内单调递增版本号 */
    private Integer versionNo;

    /** {properties:[], functions:[], events:[]} 全量快照 */
    private String modelJson;

    /** 与上一版的兼容性结论（记录不兼容项，强制发布时必填说明） */
    private String compatNote;

    private LocalDateTime createTime;
}
