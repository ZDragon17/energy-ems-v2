import request from './request'
import type { PageResult } from './site'

export type AlertLevel = 'urgent' | 'important' | 'info'

/** 后端 AlertRecord.status：active / ack / recovered */
export type AlertStatus = 'active' | 'ack' | 'recovered'

/** 后端 AlertRecordVO 真实字段（实体 + levelLabel） */
export interface AlertItem {
  id: number
  siteId?: number
  deviceId?: number
  /** 命中规则ID */
  ruleId?: number
  level: AlertLevel
  /** 级别中文标签：紧急 / 重要 / 提示 */
  levelLabel?: string
  /** 指标 */
  metric?: string
  /** 触发值 */
  value?: number
  message: string
  status: AlertStatus
  /** 触发时间 */
  occurTime: string
  ackTime?: string
  recoverTime?: string
}

// 后端实际路由为 /api/alert/records（参数 size 非 pageSize），
// 原路径 /api/alerts 不存在（E2E 发现 404→500 信封）
export function listAlerts(params: {
  page: number
  pageSize: number
  level?: string
  status?: string
  siteId?: number
  /** 超管下钻：平台概览 → 租户 → 站点，查看该租户告警 */
  tenantId?: number | string
}) {
  return request.get<unknown, PageResult<AlertItem>>('/alert/records',
    { params: { page: params.page, size: params.pageSize, level: params.level, status: params.status, tenantId: params.tenantId, siteId: params.siteId } })
}

export function ackAlert(id: number) {
  return request.post(`/alert/records/${id}/ack`)
}

export function recoverAlert(id: number) {
  return request.post(`/alert/records/${id}/recover`)
}

/** 批量恢复（值班批量操作）：单条失败跳过，返回实际恢复条数 */
export function batchRecoverAlerts(ids: number[]) {
  return request.post<unknown, number>('/alert/records/batch-recover', { ids })
}

/** 导出告警记录（xlsx blob）：与列表同筛选口径（级别/状态），单次上限 5000 行 */
export function exportAlertRecords(params: { level?: string; status?: string }) {
  return request.get('/alert/records/export', { responseType: 'blob', params })
}
