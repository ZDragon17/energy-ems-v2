import request from './request'

export interface MenuItem {
  id: number
  parentId: number
  name: string
  type: 'M' | 'C' | 'F'
  path?: string
  component?: string
  perm?: string
  icon?: string
  sort?: number
  children?: MenuItem[]
}

/** 全量菜单树（平台侧菜单管理） */
export function getMenuTree() {
  return request.get<unknown, MenuItem[]>('/system/menus')
}

/** 新增菜单（仅超管；C 菜单路径须已登记功能模块） */
export function createMenu(data: Partial<MenuItem>) {
  return request.post<MenuItem>('/system/menus', data)
}

/** 更新菜单（null 字段不更新，仅超管） */
export function updateMenu(id: number, data: Partial<MenuItem>) {
  return request.put<MenuItem>(`/system/menus/${id}`, data)
}

/** 删除菜单（有子菜单拒绝；先清角色-菜单关联再物理删，仅超管） */
export function deleteMenu(id: number) {
  return request.delete<void>(`/system/menus/${id}`)
}
