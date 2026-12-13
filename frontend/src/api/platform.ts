import request from './request'

export interface PlatformTenant {
  tenant_id: number
  tenant_name: string
  site_count: number
  modules: Array<{
    module_code: string
    module_name: string
    expires_at: string | null
  }>
}

export interface PlatformAlert {
  tenant_id: number
  site_id: number | null
  level: string
  message: string
  occur_time: string
}

export interface PlatformOverview {
  tenantCount: number
  siteCount: number
  deviceCount: number
  deviceOnline: number
  alertActive: number
  licenseExpiring: Array<{
    tenant_id: number
    module_code: string
    module_name: string
    expires_at: string
  }>
  tenants: PlatformTenant[]
  recentAlerts: PlatformAlert[]
}

export function getPlatformOverview() {
  return request.get<unknown, PlatformOverview>('/platform/overview')
}
