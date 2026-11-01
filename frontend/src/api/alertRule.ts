import request from './request'

/** 告警规则（后端 AlertRule，接口 /api/alert/rules） */
export interface AlertRule {
  id: number
  siteId?: number
  deviceId?: number
  /** 监控指标，如 soc / powerKw */
  metric: string
  /** 比较符：gt / lt / eq（后端 AlertEvaluator 仅支持这三种） */
  op: string
  threshold: number
  /** urgent / important / info */
  level: string
  messageTpl?: string
  /** 1=启用 0=停用（后端 Integer） */
  enabled: number
}

export function listAlertRules(siteId?: number) {
  return request.get<unknown, AlertRule[]>('/alert/rules', { params: { siteId } })
}

export function createAlertRule(data: Partial<AlertRule>) {
  return request.post<unknown, AlertRule>('/alert/rules', data)
}

export function updateAlertRule(id: number, data: Partial<AlertRule>) {
  return request.put<unknown, AlertRule>(`/alert/rules/${id}`, data)
}

export function deleteAlertRule(id: number) {
  return request.delete(`/alert/rules/${id}`)
}
