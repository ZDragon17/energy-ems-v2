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

    /** 命令请求ID（服务端生成小写hex 16..32，编码/日志/回执共用；历史行 NULL） */
    private String requestId;

    /** 实际下发 topic 的 SN 快照（ACK 匹配依据，防发后改 SN 串回执；历史行 NULL） */
    private String targetSn;

    /** 下发参数 JSON */
    private String params;

    /** 执行结果：success / failed / pending（dryRun 为策略审计专用） */
    private String result;

    /** MQTT 发布确认时刻（发布成功才写；历史行 NULL） */
    private LocalDateTime sentTime;

    /** 回执截止时刻 = 创建时间 + timeoutMs（超时扫描判定依据；历史行 NULL 不参与） */
    private LocalDateTime deadlineTime;

    /** 设备 ACK 服务器接收时刻（仅设备回执到达时写） */
    private LocalDateTime ackTime;

    /** 失败细因：平台保留 PUBLISH_FAILED/ACK_TIMEOUT/GATEWAY_UNAVAILABLE；设备侧缺省 DEVICE_ERROR */
    private String errorCode;

    /** 失败诊断文本（≤256，纯展示，不参与状态判断） */
    private String errorMessage;

    /** 操作人ID */
    private Long operatorId;

    /** 创建时间 */
    private LocalDateTime createTime;
}
