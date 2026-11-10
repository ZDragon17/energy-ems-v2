import request from './request'

/** 产品模板（后端 ProductTemplate） */
export interface ProductTemplate {
  id: number
  category: string
  name: string
  manufacturer?: string
  model?: string
  status: number
  thingModelJson?: string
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
