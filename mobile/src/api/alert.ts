import request from './request'

/** 后端 AlertRecordVO */
export interface AlertItem {
  id: number
  siteId?: number
  deviceId?: number
  level: string // urgent / important / info
  levelLabel?: string
  metric?: string
  value?: number
  message?: string
  status: string // active / recovered
  occurTime: string
  ackTime?: string
  recoverTime?: string
}

/** MyBatis-Plus Page 序列化结构 */
export interface PageResult<T> {
  records: T[]
  total: number
  size: number
  current: number
  pages: number
}

/** GET /api/alert/records 分页查询（page 从 1 开始） */
export function getAlertList(page = 1, size = 20) {
  return request<PageResult<AlertItem>>({ url: '/alert/records', data: { page, size } })
}

/** POST /api/alert/records/{id}/ack 确认告警（后端无"已读"概念，确认即处理） */
export function ackAlert(id: number) {
  return request<AlertItem>({ url: `/alert/records/${id}/ack`, method: 'POST' })
}

/** POST /api/work-orders/from-alert/{id} 告警一键转运维工单（标题缺省取告警摘要） */
export function transferToWorkOrder(id: number) {
  return request<unknown>({ url: `/work-orders/from-alert/${id}`, method: 'POST', data: {} })
}
