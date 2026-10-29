package com.energy.device.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 远程下发命令日志实体，对应表 device_command_log。
 */
@Data
@TableName("device_command_log")
public class DeviceCommandLog {

    /** 主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 设备ID */
    private Long deviceId;

    /** 功能码 */
    private String functionCode;

    /** 下发参数 JSON */
    private String params;

    /** 执行结果：success / failed / pending */
    private String result;

    /** 操作人ID */
    private Long operatorId;

    /** 创建时间 */
    private LocalDateTime createTime;
}
