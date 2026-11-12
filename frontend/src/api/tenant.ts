import request from './request'
import type { WhiteLabelConfig } from './whiteLabel'

export interface TenantVO {
  id: number
  name: string
  contact: string | null
  phone: string | null
  status: number
  createTime: string | null
  siteCount: number
  moduleCount: number
  adminUsername: string | null
  whiteLabelName: string | null
}

export interface CreateTenantReq {
  name: string
  contact?: string
  phone?: string
  username: string
  nickname?: string
  password: string
  /** 勾选的付费功能模块码（免费模块随租户默认开通） */
  modules?: string[]
  /** 付费模块统一到期日 yyyy-MM-dd；空=永久 */
  expiry?: string
  whiteLabel?: WhiteLabelConfig
}

export function getTenants() {
  return request.get<unknown, TenantVO[]>('/tenants')
}

export function createTenant(req: CreateTenantReq) {
  return request.post<unknown, number>('/tenants', req)
}

export function updateTenant(id: number, body: Partial<TenantVO>) {
  return request.put<unknown, void>(`/tenants/${id}`, body)
}

export function updateTenantWhiteLabel(id: number, wl: WhiteLabelConfig) {
  return request.put<unknown, void>(`/tenants/${id}/white-label`, wl)
}

/** 重置客户管理员密码（平台代重置；返回被重置的账号名，目标账号下次登录强制改密） */
export function resetTenantAdminPassword(id: number, password: string) {
  return request.post<unknown, string>(`/tenants/${id}/admin/reset-password`, { password })
}

/** 查询租户白标配置（平台代配回显；未配置返回 null） */
export function getTenantWhiteLabel(id: number) {
  return request.get<unknown, WhiteLabelConfig | null>(`/tenants/${id}/white-label`)
}
