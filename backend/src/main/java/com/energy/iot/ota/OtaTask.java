package com.energy.iot.ota;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * OTA 任务（ota_task 表）。
 */
@Data
@TableName("ota_task")
public class OtaTask {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long firmwareId;

    private String name;

    private Integer batchSize;

    private Integer batchIntervalSeconds;

    /** pending / running / paused / completed / failed / rolled_back */
    private String status;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
