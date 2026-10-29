import request from './request'

export interface WhiteLabel {
  systemName: string
  logoUrl?: string
  copyright?: string
}

export interface Site {
  id: number
  name: string
  address?: string
  capacityKva?: number
  status?: string
}

export interface PageResult<T> {
  list: T[]
  total: number
}

export function getPublicWhiteLabel() {
  return request.get<unknown, WhiteLabel>('/white-label/public')
}

export function listSites(params: { page: number; pageSize: number; keyword?: string }) {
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
