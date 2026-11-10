import request from './request'

export interface LicenseStatus {
  code: string
  name: string
  tier: 'FREE' | 'PREMIUM'
  group: string
  granted: boolean
  expired: boolean
  expiresAt: string | null
}

export interface ModuleDef {
  code: string
  name: string
  tier: 'FREE' | 'PREMIUM'
  group: string
}

/**
 * 分组兜底映射：服务端 ModuleCatalog 未下发 group 字段（旧版后端）时，
 * 前端按本映射自解释分组，保证抽屉/向导在滚动部署期仍按功能域正确渲染；
 * 新版后端（catalog/status 含 group）优先使用服务端分组，本映射仅作降级。
 */
export const MODULE_GROUP_FALLBACK: Record<string, string> = {
  dashboard: '基础功能',
  alert: '基础功能',
  asset: '基础功能',
  energy: '基础功能',
  // admin（平台管理）是权限门禁标记，面向租户的目录/授权清单已隐藏，不参与分组回退
  storage: '储能与收益',
  revenue: '储能与收益',
  reports: '储能与收益',
  carbon: '能碳与可视化',
  demand: '能碳与可视化',
  compute: '能碳与可视化',
  oneline: '能碳与可视化',
  evcs: '新能源运营',
  vpp: '新能源运营',
  workorder: '新能源运营',
  bigscreen: '数据大屏',
}

/** 归一化分组名：服务端优先，缺失时回退本地映射 */
export function groupOf(code: string, group?: string): string {
  return group || MODULE_GROUP_FALLBACK[code] || '其他'
}

export function getLicenseCatalog() {
  return request.get<unknown, ModuleDef[]>('/licenses/catalog')
}

export function getLicenseStatus(tenantId: number) {
  return request.get<unknown, LicenseStatus[]>('/licenses/status/' + tenantId)
}

export function generateLicenseCode(tenantId: number, modules: string[], expiry: string) {
  // 激活码绑定目标租户（复审 P2-6）：签发时选定，激活侧校验一致，防一码多租户重放
  return request.post<unknown, { code: string }>('/licenses/generate', { tenantId, modules, expiry })
}

export function activateLicense(tenantId: number, code: string) {
  return request.post<unknown, { activated: string[]; expiresAt: string }>(`/licenses/activate/${tenantId}`, { code })
}

export function grantLicense(tenantId: number, module: string, expiry?: string) {
  return request.post<unknown, void>('/licenses/grant', { tenantId, module, expiry })
}

export function revokeLicense(tenantId: number, module: string) {
  return request.post<unknown, void>('/licenses/revoke', { tenantId, module })
}
