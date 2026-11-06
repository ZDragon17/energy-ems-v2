package com.energy.device.dto;

/**
 * 设备命令回执（MQTT {@code energy/{sn}/command/ack} payload 解析结果）。
 *
 * <p>字段契约（G2-A）：requestId 必填、原样回显；status 必填且仅 success/failed；
 * errorCode 可选（failed 缺省 DEVICE_ERROR，平台保留码不可由设备伪造）；
 * errorMessage 可选 ≤256 仅诊断；ts 仅诊断（本值对象不保留，服务器接收时刻为准）；
 * sn 可省，出现时必须与 topic SN 一致，否则拒绝整条 ACK。</p>
 *
 * @param requestId    服务端下发的命令请求ID（必填）
 * @param status       success / failed（必填，非法值拒绝整条 ACK）
 * @param errorCode    失败细因 [A-Z0-9_]{1,64}，成功时忽略
 * @param errorMessage 诊断文本，可选 ≤256
 * @param sn           payload 自述 SN，可选；出现时必须与 topic SN 一致
 */
public record CommandAck(String requestId, String status, String errorCode,
                         String errorMessage, String sn) {
}
