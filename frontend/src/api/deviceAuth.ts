import request from './request'

/**
 * 对应后端 DeviceApiKey：列表仅元数据（keySuffix 尾 4 位），明文只在
 * 签发/轮换响应里出现一次，落库的是哈希，前端须当场展示给用户复制。
 */
export interface DeviceApiKeyRow {
  id: number
  deviceId: number
  /** 明文尾 4 位（如 ...ab12），用于人工比对 */
  keySuffix?: string
  /** active / revoked */
  status?: string
  expireAt?: string
  lastUsedAt?: string
  createTime?: string
}

export function listDeviceKeys(deviceId: number | string) {
  return request.get<unknown, DeviceApiKeyRow[]>(`/device-auth/devices/${deviceId}/keys`)
}

/** 签发：返回明文（仅此一次），管理员 */
export function issueDeviceKey(deviceId: number | string) {
  return request.post<unknown, { key: string }>(`/device-auth/devices/${deviceId}/keys`)
}

/** 吊销（管理员）：立即失效 */
export function revokeDeviceKey(keyId: number) {
  return request.delete<unknown, void>(`/device-auth/keys/${keyId}`)
}

/** 轮换（管理员）：旧 Key 立即失效，返回新明文（仅此一次） */
export function rotateDeviceKey(keyId: number) {
  return request.post<unknown, { key: string }>(`/device-auth/keys/${keyId}/rotate`)
}
