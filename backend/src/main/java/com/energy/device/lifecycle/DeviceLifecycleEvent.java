package com.energy.device.lifecycle;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 设备生命周期事件（M2.5）：register/activate/bind/unbind/offline/scrap 审计留痕，
 * 离线事件必须带原因（IoT 纪律：离线判定基于心跳超时，原因入 detail）。
 */
@Data
@TableName("device_lifecycle_event")
public class DeviceLifecycleEvent {

    public static final String REGISTER = "register";
    public static final String ACTIVATE = "activate";
    public static final String BIND = "bind";
    public static final String UNBIND = "unbind";
    public static final String OFFLINE = "offline";
    public static final String SCRAP = "scrap";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long deviceId;

    /** register/activate/bind/unbind/offline/scrap */
    private String eventType;

    /** 事件说明（离线原因/操作人等） */
    private String detail;

    private LocalDateTime createTime;
}
