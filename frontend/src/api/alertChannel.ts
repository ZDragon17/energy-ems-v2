import request from './request'

/** 告警站外通知渠道（租户级 webhook：企业微信/钉钉/飞书机器人、运维网关） */
export interface AlertChannel {
  id: number
  name: string
  url: string
  /** 密钥不回显，仅告知是否已设置 */
  secretSet: boolean
  /** 最低推送级别：info=全部 / important=重要及以上 / urgent=仅紧急 */
  minLevel: 'info' | 'important' | 'urgent'
  enabled: number
}

export interface AlertChannelSave {
  name: string
  url: string
  /** 留空=保持原密钥（编辑）/ 不设密钥（新建） */
  secret?: string
  minLevel: AlertChannel['minLevel']
  enabled: number
}

export interface ChannelTestResult {
  ok: boolean
  /** 对端 HTTP 状态码；网络/校验失败为 null */
  status: number | null
  message: string
}

export function listAlertChannels() {
  return request.get<unknown, AlertChannel[]>('/alert/channels')
}

export function createAlertChannel(data: AlertChannelSave) {
  return request.post<unknown, AlertChannel>('/alert/channels', data)
}

export function updateAlertChannel(id: number, data: AlertChannelSave) {
  return request.put<unknown, AlertChannel>(`/alert/channels/${id}`, data)
}

export function deleteAlertChannel(id: number) {
  return request.delete(`/alert/channels/${id}`)
}

/** 向渠道发送一条测试通知（同步返回对端结果） */
export function testAlertChannel(id: number) {
  return request.post<unknown, ChannelTestResult>(`/alert/channels/${id}/test`)
}
