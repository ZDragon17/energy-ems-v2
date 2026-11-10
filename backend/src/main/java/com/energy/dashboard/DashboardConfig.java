package com.energy.dashboard;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 可配置看板（dashboard_config 表）：草稿/发布两态，画布 1920×1080 像素坐标。
 */
@Data
@TableName("dashboard_config")
public class DashboardConfig implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private String name;

    /** 编辑中布局 JSON：{cards:[{id,type,title,x,y,w,h,opts}]} */
    private String draftJson;

    /** 发布后布局 JSON（null=未发布，前端回退内置布局） */
    private String publishedJson;

    private LocalDateTime publishTime;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
