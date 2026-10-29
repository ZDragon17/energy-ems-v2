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

export function listAlerts(params: { page: number; pageSize: number; level?: string }) {
  return request.get<unknown, PageResult<AlertItem>>('/alerts', { params })
}

export function ackAlert(id: number) {
  return request.post(`/alerts/${id}/ack`)
}

export function recoverAlert(id: number) {
  return request.post(`/alerts/${id}/recover`)
}
