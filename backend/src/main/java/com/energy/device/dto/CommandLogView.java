package com.energy.device.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 命令执行结果查询视图：GET /api/devices/{deviceId}/commands/{commandId} 返回体。
 *
 * <p>各时间字段未知/历史行可 null；errorCode/errorMessage 仅失败时有值，
 * errorMessage 为纯文本诊断，按纯文本返回/渲染。</p>
 */
@Data
public class CommandLogView {

    /** 命令日志ID */
    private Long id;

    /** 设备ID */
    private Long deviceId;

    /** 功能码 */
    private String functionCode;

    /** 命令请求ID（历史行 null） */
    private String requestId;

    /** 执行结果：success / failed / pending（历史无请求ID的 pending 结果未知） */
    private String result;

    /** MQTT 发布确认时刻（历史行 null） */
    private LocalDateTime sentTime;

    /** 回执截止时刻（历史行 null） */
    private LocalDateTime deadlineTime;

    /** 设备 ACK 服务器接收时刻（未回执 null） */
    private LocalDateTime ackTime;

    /** 失败细因（成功/历史行 null） */
    private String errorCode;

    /** 失败诊断文本（null 允许） */
    private String errorMessage;
}
