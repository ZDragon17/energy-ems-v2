package com.energy.workorder;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 工单流转留痕（work_order_event 表）。
 */
@Data
@TableName("work_order_event")
public class WorkOrderEvent implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long orderId;

    /** create / assign / start / resolve / close(验收关闭) / cancel(取消关单) / reopen(重开处理) */
    private String action;

    private String fromStatus;

    private String toStatus;

    private Long operatorId;

    private String note;

    private LocalDateTime createTime;
}
