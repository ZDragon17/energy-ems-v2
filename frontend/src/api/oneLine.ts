import request from './request'

/** 画布尺寸（编辑器与运行态一致） */
export const OL_CANVAS_W = 4000
export const OL_CANVAS_H = 2400

/** 图元类型（后端 OneLineDiagramService 白名单同源） */
export const OL_NODE_TYPES = [
  'busbar',
  'breaker',
  'disconnector',
  'transformer',
  'load',
  'pv',
  'storage',
  'meter'
] as const

export type OlNodeType = (typeof OL_NODE_TYPES)[number]

export interface OlBinding {
  /** 遥测指标名 */
  metric: string
  /** value=遥测数值显示，status=遥信状态（开关分合） */
  role: 'value' | 'status'
}

export interface OlNode {
  id: string
  type: OlNodeType
  x: number
  y: number
  label: string
  bindings: OlBinding[]
}

export interface OlLink {
  from: string
  to: string
}

export interface OlSvg {
  nodes: OlNode[]
  links: OlLink[]
}

/** 对应后端 OneLineDiagram（one_line_diagram 表） */
export interface OneLineDiagram {
  id?: number
  siteId: number
  name: string
  svgJson: string
  publishedJson?: string | null
  publishTime?: string
  enabled?: number
}

export function listOneLineDiagrams(siteId: number) {
  return request.get<unknown, OneLineDiagram[]>('/oneline', { params: { siteId } })
}

export function getOneLineDiagram(id: number) {
  return request.get<unknown, OneLineDiagram>(`/oneline/${id}`)
}

export function createOneLineDiagram(siteId: number, name: string, svgJson: string) {
  return request.post<unknown, OneLineDiagram>('/oneline', { siteId, name, svgJson })
}

export function saveOneLineSvg(id: number, svgJson: string) {
  return request.put<unknown, OneLineDiagram>(`/oneline/${id}/svg`, { svgJson })
}

export function publishOneLine(id: number) {
  return request.post<unknown, OneLineDiagram>(`/oneline/${id}/publish`)
}

export function resetOneLineToPublished(id: number) {
  return request.post<unknown, OneLineDiagram>(`/oneline/${id}/reset`)
}

export function deleteOneLineDiagram(id: number) {
  return request.delete(`/oneline/${id}`)
}

export function parseOlSvg(json: string | null | undefined): OlSvg | null {
  if (!json) return null
  try {
    const parsed = JSON.parse(json) as OlSvg
    return Array.isArray(parsed.nodes) && Array.isArray(parsed.links) ? parsed : null
  } catch {
    return null
  }
}
