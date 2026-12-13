import request from './request'

/** 对应后端 ReportTemplate（report_template 表） */
export interface ReportTemplate {
  id?: number
  siteId: number
  name: string
  granularity: 'day'
  /** JSON 字符串：[{"ref":"metric 名","label":"显示名","agg":"SUM|AVG"}] */
  rowsJson: string
  enabled?: number
}

export interface ReportRowDef {
  ref: string
  label: string
  agg: 'SUM' | 'AVG' | 'DELTA'
}

export interface ReportPreview {
  columns: string[]
  rows: Array<{ label: string; ref: string; agg: string; values: Array<number | null> }>
  note: string
}

export function listReportTemplates(siteId: number) {
  return request.get<unknown, ReportTemplate[]>('/reports/templates', { params: { siteId } })
}

export function createReportTemplate(data: ReportTemplate) {
  return request.post<unknown, ReportTemplate>('/reports/templates', data)
}

export function updateReportTemplate(id: number, data: ReportTemplate) {
  return request.put<unknown, ReportTemplate>(`/reports/templates/${id}`, data)
}

export function deleteReportTemplate(id: number) {
  return request.delete(`/reports/templates/${id}`)
}

export function previewReport(id: number, siteId: number, start: string, end: string) {
  return request.get<unknown, ReportPreview>(`/reports/${id}/preview`, {
    params: { siteId, start, end }
  })
}

/** Excel 导出（blob；调用方走 createObjectURL 下载） */
export function exportReport(id: number, siteId: number, start: string, end: string) {
  return request.get<unknown, Blob>(`/reports/${id}/export`, {
    params: { siteId, start, end },
    responseType: 'blob'
  })
}
