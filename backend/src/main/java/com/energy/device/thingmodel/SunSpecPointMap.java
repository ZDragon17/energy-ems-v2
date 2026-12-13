package com.energy.device.thingmodel;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * SunSpec 产品点位映射：产品 → (模型ID, 官方点位名) → 项目 metric + 量纲倍率。
 *
 * <p>模型定义与 sunssf 来自官方 JSON，本表只存可配置的映射部分；
 * 未配置的产品回落 codec 内置默认映射。</p>
 */
@Data
@TableName("sunspec_point_map")
public class SunSpecPointMap {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 产品模板ID */
    private Long productId;

    /** 点位映射版本（与 thing_model_version.version_no 对齐；空=落当前版本） */
    private Integer versionNo;

    /** SunSpec 模型 ID（1/101/103/203 等） */
    private Integer modelId;

    /** 官方模型定义中的点位字段名（如 W / Hz / WH） */
    private String pointName;

    /** 项目遥测指标名（须匹配 [A-Za-z0-9_.]+） */
    private String metric;

    /** 附加量纲倍率：工程值 × 10^unitScale，叠加在运行时 sunssf 之后 */
    private Integer unitScale;

    private LocalDateTime createTime;
}
