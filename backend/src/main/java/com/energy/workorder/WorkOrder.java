package com.energy.workorder;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 运维工单（work_order 表）：告警一键转单或手工建单。
 */
@Data
@TableName("work_order")
public class WorkOrder implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 状态机（WorkOrderService.ALLOWED_ACTIONS） */
    public static final String OPEN = "open";
    public static final String PROCESSING = "processing";
    public static final String RESOLVED = "resolved";
    public static final String CLOSED = "closed";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    /** 来源告警记录（手工建单为空） */
    private Long alertRecordId;

    private String title;

    private String description;

    /** 处理人 sys_user.id（空=未派单） */
    private Long assigneeId;

    /** open / processing / resolved / closed */
    private String status;

    /** urgent / high / normal / low */
    private String priority;

    private LocalDateTime deadline;

    private String resolveNote;

    private Long createBy;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    private LocalDateTime finishTime;
}
