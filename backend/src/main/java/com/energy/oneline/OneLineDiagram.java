package com.energy.oneline;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 一次图（one_line_diagram 表）：站点电气主接线，图元 + 拓扑连线 + 点位绑定。
 */
@Data
@TableName("one_line_diagram")
public class OneLineDiagram implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private String name;

    /** 编辑态 JSON：{nodes:[{id,type,x,y,label,bindings}],links:[{from,to}]} */
    private String svgJson;

    /** 发布态 JSON（null=未发布） */
    private String publishedJson;

    private LocalDateTime publishTime;

    private Integer enabled;

    private Integer deleted;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
