import request from './request'

/** 产品模板（后端 ProductTemplate） */
export interface ProductTemplate {
  id: number
  /** 设备类型外键（V65 维度化） */
  typeId?: number
  category: string
  name: string
  /** 厂商外键（V65 维度化） */
  manufacturerId?: number
  manufacturer?: string
  model?: string
  status: number
  thingModelJson?: string
  /** 派生来源产品ID（同类设备接入） */
  parentId?: number
  /** 派生来源物模型版本 */
  sourceVersionNo?: number
}

/** 设备类型字典（V65 平台共享目录） */
export interface DeviceType {
  id: number
  code: string
  name: string
  description?: string
  sort?: number
  enabled: number
}

/** 厂商/品牌字典（V65 平台共享目录） */
export interface Manufacturer {
  id: number
  name: string
  contact?: string
  website?: string
  remark?: string
  enabled: number
}

/** 设备类型列表（登录可读；includeDisabled 供管理页） */
export function listDeviceTypes(includeDisabled = false) {
  return request.get<unknown, DeviceType[]>('/devices/catalog/types', { params: { includeDisabled } })
}

export function createDeviceType(data: Partial<DeviceType>) {
  return request.post<unknown, DeviceType>('/devices/catalog/types', data)
}

export function updateDeviceType(id: number, data: Partial<DeviceType>) {
  return request.put<unknown, DeviceType>(`/devices/catalog/types/${id}`, data)
}

export function deleteDeviceType(id: number) {
  return request.delete(`/devices/catalog/types/${id}`)
}

/** 厂商列表（登录可读；includeDisabled 供管理页） */
export function listManufacturers(includeDisabled = false) {
  return request.get<unknown, Manufacturer[]>('/devices/catalog/manufacturers', { params: { includeDisabled } })
}

export function createManufacturer(data: Partial<Manufacturer>) {
  return request.post<unknown, Manufacturer>('/devices/catalog/manufacturers', data)
}

export function updateManufacturer(id: number, data: Partial<Manufacturer>) {
  return request.put<unknown, Manufacturer>(`/devices/catalog/manufacturers/${id}`, data)
}

export function deleteManufacturer(id: number) {
  return request.delete(`/devices/catalog/manufacturers/${id}`)
}

/** 物模型版本快照 */
export interface ThingModelVersion {
  id: number
  productId: number
  versionNo: number
  modelJson: string
  compatNote?: string
  createTime: string
}

/** Modbus 寄存器映射（新增行的 addr/type/scale 留空必填） */
export interface RegisterMap {
  id?: number
  metric: string
  registerAddr?: number
  registerType?: string
  scale?: number
}

export function listProducts() {
  return request.get<unknown, ProductTemplate[]>('/devices/products')
}

/** 新建产品模板（后端 ProductTemplateRequest：category/name 必填） */
export function createProduct(data: Partial<ProductTemplate>) {
  return request.post<unknown, ProductTemplate>('/devices/products', data)
}

export function updateProduct(id: number, data: Partial<ProductTemplate>) {
  return request.put<unknown, ProductTemplate>(`/devices/products/${id}`, data)
}

export function deleteProduct(id: number) {
  return request.delete(`/devices/products/${id}`)
}

export function listProductsByCategory(category: string) {
  return request.get<unknown, ProductTemplate[]>(`/devices/products/category/${category}`)
}

export function publishThingModel(
  productId: number,
  data: { modelJson: string; force: boolean }
) {
  return request.post(`/devices/products/${productId}/thing-model/publish`, data)
}

export function validateThingModel(productId: number, modelJson: string) {
  return request.post(`/devices/products/${productId}/thing-model/validate`, { modelJson })
}

export function listThingModelVersions(productId: number) {
  return request.get<unknown, ThingModelVersion[]>(
    `/devices/products/${productId}/thing-model/versions`
  )
}

export function getRegisterMap(productId: number) {
  return request.get<unknown, RegisterMap[]>(
    `/devices/products/${productId}/thing-model/register-map`
  )
}

export function saveRegisterMap(productId: number, mappings: RegisterMap[]) {
  return request.post<unknown, RegisterMap[]>(
    `/devices/products/${productId}/thing-model/register-map`,
    mappings
  )
}

/** SunSpec 模型点位映射（V89 + V90 版本化） */
export interface SunSpecPointMap {
  id?: number
  versionNo?: number
  modelId: number
  pointName: string
  metric: string
  unitScale: number
}

export function getSunSpecMap(productId: number) {
  return request.get<unknown, SunSpecPointMap[]>(
    `/devices/products/${productId}/thing-model/sunspec-map`
  )
}

export function saveSunSpecMap(productId: number, mappings: SunSpecPointMap[]) {
  return request.post<unknown, SunSpecPointMap[]>(
    `/devices/products/${productId}/thing-model/sunspec-map`,
    mappings
  )
}

/** 从同类产品派生（复制指定版本物模型 + 两套映射） */
export function deriveProduct(data: {
  parentId: number
  versionNo: number
  name: string
  manufacturer?: string
  model?: string
}) {
  return request.post<unknown, ProductTemplate>('/devices/products/0/thing-model/derive', data)
}

/** 一键导入：物模型 + 两套映射 */
export function importThingModel(
  productId: number,
  data: {
    modelJson: string
    registerMaps: RegisterMap[]
    sunSpecMaps: SunSpecPointMap[]
    force: boolean
  }
) {
  return request.post<unknown, ThingModelVersion>(
    `/devices/products/${productId}/thing-model/import`,
    data
  )
}

/** 发布前一致性预检 */
export function checkThingModelConsistency(productId: number, modelJson: string) {
  return request.post<unknown, string[]>(
    `/devices/products/${productId}/thing-model/check-consistency`,
    { modelJson }
  )
}

/** 按版本回看寄存器映射 */
export function getRegisterMapOfVersion(productId: number, versionNo: number) {
  return request.get<unknown, RegisterMap[]>(
    `/devices/products/${productId}/thing-model/version/${versionNo}/register-map`
  )
}
