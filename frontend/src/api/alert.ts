import request from './request'
import type { PageResult } from './site'

export type AlertLevel = 'urgent' | 'important' | 'info'

export type AlertStatus = 'active' | 'acknowledged' | 'recovered'

export interface AlertItem {
  id: number
  level: AlertLevel
  title: string
  content?: string
  status: AlertStatus
  deviceName?: string
  createdAt: string
}

// 后端实际路由为 /api/alert/records（参数 size 非 pageSize），
// 原路径 /api/alerts 不存在（E2E 发现 404→500 信封）
export function listAlerts(params: {
  page: number
  pageSize: number
  level?: string
  status?: string
}) {
  return request.get<unknown, PageResult<AlertItem>>('/alert/records',
    { params: { page: params.page, size: params.pageSize, level: params.level, status: params.status } })
}

export function ackAlert(id: number) {
  return request.post(`/alert/records/${id}/ack`)
}

export function recoverAlert(id: number) {
  return request.post(`/alert/records/${id}/recover`)
}
