package com.energy.iot.shadow;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 设备影子实体（device_shadow 表）。
 */
@Data
@TableName("device_shadow")
public class DeviceShadow {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String deviceSn;

    private Long tenantId;

    /** 平台期望态（JSON 对象字符串） */
    private String desiredState;

    /** 设备报告态（JSON 对象字符串） */
    private String reportedState;

    /** 乐观锁版本，每次更新 +1 */
    private Long version;

    private LocalDateTime lastReportAt;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
