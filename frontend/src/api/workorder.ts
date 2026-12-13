import request from './request'

/** 对应后端 WorkOrder（work_order 表） */
export interface WorkOrder {
  id?: number
  siteId: number
  alertRecordId?: number
  title: string
  description?: string
  assigneeId?: number
  /** open / processing / resolved / closed */
  status: 'open' | 'processing' | 'resolved' | 'closed'
  /** urgent / high / normal / low */
  priority: 'urgent' | 'high' | 'normal' | 'low'
  deadline?: string
  resolveNote?: string
  createTime?: string
  finishTime?: string
}

export interface WorkOrderEvent {
  id: number
  action: string
  fromStatus?: string
  toStatus?: string
  operatorId?: number
  note?: string
  createTime: string
}

export function listWorkOrders(params: { siteId?: number; status?: string; assigneeId?: number }) {
  return request.get<unknown, WorkOrder[]>('/work-orders', { params })
}

export function getWorkOrder(id: number) {
  return request.get<unknown, { order: WorkOrder; events: WorkOrderEvent[] }>(`/work-orders/${id}`)
}

export function createWorkOrder(data: Partial<WorkOrder>) {
  return request.post<unknown, WorkOrder>('/work-orders', data)
}

/** 告警一键转单（title 缺省取告警摘要） */
export function createFromAlert(alertRecordId: number, data?: { title?: string; priority?: string }) {
  return request.post<unknown, WorkOrder>(`/work-orders/from-alert/${alertRecordId}`, data ?? {})
}

/** 状态流转：action=start/resolve/close(验收关闭)/cancel(取消关单)/reopen(重开处理)；resolve/close/cancel/reopen 须带 note */
export function transitionWorkOrder(
  id: number,
  action: 'start' | 'resolve' | 'close' | 'cancel' | 'reopen',
  note?: string
) {
  return request.post<unknown, WorkOrder>(`/work-orders/${id}/transition`, { action, note })
}

export function assignWorkOrder(id: number, assigneeId: number) {
  return request.post<unknown, WorkOrder>(`/work-orders/${id}/assign`, { assigneeId })
}
