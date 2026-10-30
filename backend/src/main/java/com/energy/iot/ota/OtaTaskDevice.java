package com.energy.iot.ota;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * OTA 任务设备明细（ota_task_device 表）。
 */
@Data
@TableName("ota_task_device")
public class OtaTaskDevice {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long taskId;

    private Long deviceId;

    /** pending / notified / downloading / verified / success / failed / rolled_back */
    private String status;

    private String errorMsg;

    private Integer batchNo;

    private LocalDateTime updateTime;
}
