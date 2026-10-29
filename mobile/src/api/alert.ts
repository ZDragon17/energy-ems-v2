import request from './request'

export type AlertLevel = 1 | 2 | 3 // 1紧急 2重要 3提示

export interface AlertItem {
  id: string
  level: AlertLevel
  title: string
  deviceName: string
  content: string
  occurTime: string
  read: boolean
}

/** GET /api/alert/list */
export function getAlertList() {
  return request<AlertItem[]>({ url: '/alert/list' })
}

/** POST /api/alert/:id/read */
export function readAlert(id: string) {
  return request<void>({ url: `/alert/${id}/read`, method: 'POST' })
}
