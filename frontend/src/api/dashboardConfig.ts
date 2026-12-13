import request from './request'

/** 画布尺寸（与 BigScreen 1920×1080 等比缩放一致） */
export const CANVAS_W = 1920
export const CANVAS_H = 1080

/** 内置卡片类型（后端 DashboardConfigService 白名单同源） */
export const CARD_TYPES = [
  'power-curve',
  'composition',
  'ranking',
  'soc',
  'load',
  'kpi',
  'alerts',
  'cptrend'
] as const

export type DashCardType = (typeof CARD_TYPES)[number]

/** 单实例卡片（渲染器按类型挂既有图表实例） */
export const SINGLETON_TYPES: DashCardType[] = [
  'power-curve',
  'composition',
  'ranking',
  'soc',
  'load',
  'kpi',
  'alerts'
]

export interface DashCard {
  id: string
  type: DashCardType
  title: string
  x: number
  y: number
  w: number
  h: number
  opts?: { siteId?: number; code?: string }
}

export interface DashLayout {
  cards: DashCard[]
}

/** 对应后端 DashboardConfig（dashboard_config 表） */
export interface DashboardConfig {
  id?: number
  tenantId?: number
  name: string
  draftJson: string
  publishedJson?: string | null
  publishTime?: string
}

export function listDashboards() {
  return request.get<unknown, DashboardConfig[]>('/dashboards')
}

export function getDefaultDashboard() {
  return request.get<unknown, DashboardConfig | null>('/dashboards/default')
}

export function createDashboard(name: string, draftJson: string) {
  return request.post<unknown, DashboardConfig>('/dashboards', { name, draftJson })
}

export function saveDashboardDraft(id: number, draftJson: string) {
  return request.put<unknown, DashboardConfig>(`/dashboards/${id}/draft`, { draftJson })
}

export function deleteDashboard(id: number) {
  return request.delete<unknown, void>(`/dashboards/${id}`)
}

export function publishDashboard(id: number) {
  return request.post<unknown, DashboardConfig>(`/dashboards/${id}/publish`)
}

export function parseLayout(config: DashboardConfig | null | undefined): DashLayout | null {
  const json = config?.publishedJson
  if (!json) return null
  try {
    const parsed = JSON.parse(json) as DashLayout
    return Array.isArray(parsed.cards) ? parsed : null
  } catch {
    return null
  }
}

/** 设计器用：解析草稿（大屏运行态用 parseLayout 读发布版——两态分离，复审 P2-3） */
export function parseDraft(config: DashboardConfig | null | undefined): DashLayout | null {
  const json = config?.draftJson
  if (!json) return null
  try {
    const parsed = JSON.parse(json) as DashLayout
    return Array.isArray(parsed.cards) ? parsed : null
  } catch {
    return null
  }
}
