import request from './request'

export interface WhiteLabel {
  systemName: string
  logoUrl?: string
  /** 登录页背景图地址（后端 WhiteLabelVO；空=使用默认渐变背景） */
  loginBgUrl?: string
  /** 浏览器标签页图标地址（后端 WhiteLabelVO；空=使用默认 favicon.svg） */
  faviconUrl?: string
}

export interface Site {
  id: number
  tenantId?: number
  name: string
  /** 站点类型：factory / evcs / home */
  type?: string
  address?: string
  /** 装机容量（kW，后端 SiteVO.capacityKw） */
  capacityKw?: number
  /** 变压器容量（后端字段 transformerKva） */
  transformerKva?: number
  /** 初始投资额（元）：投资回收测算来源，空=未配置（后端 SiteSaveReq/SiteVO） */
  initialInvestment?: number | null
  /** 光伏装机容量（kW）：AI 光伏预测来源，空=未配置 */
  pvCapacityKw?: number | null
  /** 储能额定功率（kW）：AI 调度建议来源，空=未配置 */
  storagePowerKw?: number | null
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

export function listSites(params: { pageNum: number; pageSize: number; name?: string; tenantId?: number }) {
  return request.get<unknown, PageResult<Site>>('/sites', { params })
}

export function getSite(id: number | string) {
  return request.get<unknown, Site>(`/sites/${id}`)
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
