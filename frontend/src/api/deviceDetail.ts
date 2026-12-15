import request from './request'

/** 设备台账（后端 DeviceInstance 实体，接口 GET /api/devices/{id}） */
export interface DeviceInstance {
  id: number
  siteId?: number
  productId?: number
  sn?: string
  name: string
  protocol?: string
  status?: string
  lastHeartbeat?: string
  createTime?: string
  updateTime?: string
}

/** 设备详情 */
export function getDevice(id: number | string) {
  return request.get<unknown, DeviceInstance>(`/devices/${id}`)
}

/** 实时状态（后端读 Redis，返回键值对） */
export function getDeviceState(id: number | string) {
  return request.get<unknown, Record<string, unknown>>(`/devices/${id}/state`)
}

export interface DeviceTelemetryHistory {
  bucketSeconds: number
  series: Array<{
    metric: string
    points: Array<{ time: string; avg: number; min: number; max: number; count: number }>
  }>
}

export function getDeviceTelemetry(id: number | string, hours: number) {
  return request.get<unknown, DeviceTelemetryHistory>(`/devices/${id}/telemetry`, { params: { hours } })
}

/**
 * 远程下发命令（管理员，后端 DeviceCommandService 落 device_command_log，
 * 返回日志 ID；设备离线时后端抛错，前端如实展示）
 */
export function sendDeviceCommand(id: number | string, data: { functionCode: string; params?: string }) {
  return request.post<unknown, number>(`/devices/${id}/command`, data)
}

/** 命令执行结果（V60 ACK 闭环读侧；result=pending/success/failed） */
export interface CommandResultView {
  id: number
  deviceId: number
  functionCode: string
  requestId?: string | null
  result: string
  sentTime?: string | null
  deadlineTime?: string | null
  ackTime?: string | null
  errorCode?: string | null
  errorMessage?: string | null
}

export function getCommandResult(deviceId: number | string, commandId: number) {
  return request.get<unknown, CommandResultView>(`/devices/${deviceId}/commands/${commandId}`)
}
