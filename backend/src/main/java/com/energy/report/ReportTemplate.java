package com.energy.report;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 自定义报表模板（report_template 表）：行=站点遥测指标，列=完整自然日。
 */
@Data
@TableName("report_template")
public class ReportTemplate implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private String name;

    /** v1 仅 day（完整自然日口径） */
    private String granularity;

    /** JSON：[{"ref":"metric 名","label":"显示名","agg":"SUM|AVG"}] */
    private String rowsJson;

    private Integer enabled;

    private Integer deleted;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
