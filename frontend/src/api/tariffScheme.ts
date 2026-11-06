import request from './request'

/**
 * 费率方案（后端 TariffScheme，接口 /api/tariff）。
 * 注意：后端仅开放方案与 TOU 时段的管理端点；
 * tariff_step（阶梯）/ tariff_demand（需量）表只有计费引擎读取，无管理接口。
 */
export interface TariffScheme {
  id: number
  /** 0 = 全局默认方案 */
  siteId: number
  name: string
  /** 计费模式：tou / stepped / demand */
  mode: string
  /** 1=平台模板 0=租户方案（后端 Integer） */
  isTemplate?: number
  effectiveDate?: string
  createTime?: string
  updateTime?: string
}

export interface TariffTouPeriod {
  id: number
  schemeId: number
  /** peak / flat / valley */
  periodType: string
  /** HH:mm:ss（pgjdbc 不支持 24:00，结束时间上限 23:59:59） */
  startTime: string
  endTime: string
  price: number
}

/** 阶梯档（tariff_step，stepped 模式） */
export interface TariffStep {
  id: number
  schemeId: number
  stepIndex: number
  lowerKwh: number
  /** 空值 = 上不封顶 */
  upperKwh?: number
  price: number
}

/** 需量电价（tariff_demand，demand 模式） */
export interface TariffDemand {
  id: number
  schemeId: number
  pricePerKw: number
  /** max / forecast（后端白名单） */
  demandType: string
}

/** 按站点列方案（siteId=0 为全局默认） */
export function listSchemesBySite(siteId: number) {
  return request.get<unknown, TariffScheme[]>(`/tariff/sites/${siteId}/schemes`)
}

/** 站点当前生效方案 */
export function getCurrentScheme(siteId: number) {
  return request.get<unknown, TariffScheme | null>(`/tariff/sites/${siteId}/scheme`)
}

export function getScheme(id: number) {
  return request.get<unknown, TariffScheme>(`/tariff/schemes/${id}`)
}

export function createScheme(data: Partial<TariffScheme>) {
  return request.post<unknown, TariffScheme>('/tariff/schemes', data)
}

export function updateScheme(id: number, data: Partial<TariffScheme>) {
  return request.put<unknown, TariffScheme>(`/tariff/schemes/${id}`, data)
}

export function deleteScheme(id: number) {
  return request.delete(`/tariff/schemes/${id}`)
}

export function listPeriods(schemeId: number) {
  return request.get<unknown, TariffTouPeriod[]>(`/tariff/schemes/${schemeId}/periods`)
}

export function addPeriod(schemeId: number, data: Omit<TariffTouPeriod, 'id' | 'schemeId'>) {
  return request.post<unknown, TariffTouPeriod>(`/tariff/schemes/${schemeId}/periods`, data)
}

export function deletePeriod(schemeId: number, periodId: number) {
  return request.delete(`/tariff/schemes/${schemeId}/periods/${periodId}`)
}

// ==================== 阶梯档（stepped 模式） ====================

export function listSteps(schemeId: number) {
  return request.get<unknown, TariffStep[]>(`/tariff/schemes/${schemeId}/steps`)
}

export function addStep(schemeId: number, data: Omit<TariffStep, 'id' | 'schemeId'>) {
  return request.post<unknown, TariffStep>(`/tariff/schemes/${schemeId}/steps`, data)
}

export function updateStep(schemeId: number, stepId: number, data: Omit<TariffStep, 'id' | 'schemeId'>) {
  return request.put<unknown, TariffStep>(`/tariff/schemes/${schemeId}/steps/${stepId}`, data)
}

export function deleteStep(schemeId: number, stepId: number) {
  return request.delete(`/tariff/schemes/${schemeId}/steps/${stepId}`)
}

// ==================== 需量电价（demand 模式） ====================

export function listDemands(schemeId: number) {
  return request.get<unknown, TariffDemand[]>(`/tariff/schemes/${schemeId}/demands`)
}

export function addDemand(schemeId: number, data: Omit<TariffDemand, 'id' | 'schemeId'>) {
  return request.post<unknown, TariffDemand>(`/tariff/schemes/${schemeId}/demands`, data)
}

export function updateDemand(schemeId: number, demandId: number, data: Omit<TariffDemand, 'id' | 'schemeId'>) {
  return request.put<unknown, TariffDemand>(`/tariff/schemes/${schemeId}/demands/${demandId}`, data)
}

export function deleteDemand(schemeId: number, demandId: number) {
  return request.delete(`/tariff/schemes/${schemeId}/demands/${demandId}`)
}

// ---- 平台电价模板（客户一键引用；平台侧维护）----

/** 平台电价模板列表（登录可读） */
export function listTariffTemplates() {
  return request.get<unknown, TariffScheme[]>('/tariff/templates')
}

/** 新建平台电价模板（仅平台方；siteId 忽略） */
export function createTariffTemplate(data: Partial<TariffScheme>) {
  return request.post<unknown, TariffScheme>('/tariff/templates', data)
}

/** 更新平台电价模板（仅平台方） */
export function updateTariffTemplate(id: number, data: Partial<TariffScheme>) {
  return request.put<unknown, TariffScheme>(`/tariff/templates/${id}`, data)
}

/** 删除平台电价模板（仅平台方；连同时段/阶梯/需量清理） */
export function deleteTariffTemplate(id: number) {
  return request.delete(`/tariff/templates/${id}`)
}

/** 从模板一键引用为客户站点方案（复制时段/阶梯） */
export function copyTariffTemplate(templateId: number, siteId: number) {
  return request.post<unknown, TariffScheme>(`/tariff/templates/${templateId}/copy?siteId=${siteId}`)
}
