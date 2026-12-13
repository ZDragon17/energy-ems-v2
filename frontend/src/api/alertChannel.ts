import request from './request'

/** 站外通知渠道类型：webhook / 企微 / 钉钉 / 飞书机器人 / 邮件 */
export type AlertChannelType = 'webhook' | 'wechat_work' | 'dingtalk' | 'feishu' | 'email'

/** 告警站外通知渠道（租户级） */
export interface AlertChannel {
  id: number
  name: string
  type: AlertChannelType
  /** webhook 原样回显；机器人地址为 masked 占位文案（含凭据，不回显）；email 固定 "-" */
  url: string
  /** 扩展配置（JSON 对象字符串）；邮件 recipients 在此，接口不回显凭据 */
  config?: string
  /** 密钥不回显，仅告知是否已设置 */
  secretSet: boolean
  /** 最低推送级别：info=全部 / important=重要及以上 / urgent=仅紧急 */
  minLevel: 'info' | 'important' | 'urgent'
  enabled: number
}

export interface AlertChannelSave {
  name: string
  type: AlertChannelType
  /** 同类型编辑留空=保留现有地址；email 固定 "-"；机器人地址含密钥时为 masked 文案 */
  url: string
  /** 扩展配置（JSON 对象字符串）；email 用 {"recipients":["a@b.com"]} */
  config?: string
  /** 留空=保持原密钥（编辑）/ 不设密钥（新建）；类型变更必须显式给新密钥 */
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
