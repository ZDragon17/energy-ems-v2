import request from './request'

export interface WhiteLabel {
  systemName: string
  logoUrl?: string
  copyright?: string
}

export interface Site {
  id: number
  name: string
  /** 站点类型：factory / evcs / home */
  type?: string
  address?: string
  /** 变压器容量（后端字段 transformerKva） */
  transformerKva?: number
  /** 1=启用 0=停用（后端 Integer） */
  status?: number
}

export interface PageResult<T> {
  records?: T[]
  list?: T[]
  total?: number
}

export function getPublicWhiteLabel() {
  return request.get<unknown, WhiteLabel>('/white-label/public')
}

export function listSites(params: { pageNum: number; pageSize: number; name?: string }) {
  return request.get<unknown, PageResult<Site>>('/sites', { params })
}

export function createSite(data: Partial<Site>) {
  return request.post('/sites', data)
}

export function updateSite(id: number, data: Partial<Site>) {
  return request.put(`/sites/${id}`, data)
}

export function deleteSite(id: number) {
  return request.delete(`/sites/${id}`)
}
