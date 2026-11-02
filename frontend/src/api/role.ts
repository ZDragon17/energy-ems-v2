import request from './request'
import type { PageResult } from './site'

/** 对应后端 RoleVO */
export interface RoleRow {
  id: number
  code: string
  name: string
  remark?: string
  createTime?: string
}

/** 对应后端 MenuVO（sys_menu 树节点）：M目录 C菜单 F按钮 */
export interface MenuNode {
  id: number
  parentId?: number
  name: string
  type: string
  path?: string
  component?: string
  perm?: string
  icon?: string
  sort?: number
  children?: MenuNode[]
}

export interface RolePage extends PageResult<RoleRow> {}

/** 角色分页（写操作仅 SUPER_ADMIN，见 SystemRoleController） */
export function listRoles(params: { pageNum: number; pageSize: number; name?: string }) {
  return request.get<unknown, RolePage>('/system/roles', { params })
}

export function createRole(data: { code: string; name: string; remark?: string }) {
  return request.post('/system/roles', data)
}

export function updateRole(id: number, data: { code: string; name: string; remark?: string }) {
  return request.put(`/system/roles/${id}`, data)
}

export function deleteRole(id: number) {
  return request.delete(`/system/roles/${id}`)
}

/** 全量菜单树（SUPER_ADMIN/admin 可读） */
export function listMenuTree() {
  return request.get<unknown, MenuNode[]>('/system/menus')
}

/** 角色已分配菜单ID（全量覆盖语义） */
export function getRoleMenus(id: number) {
  return request.get<unknown, number[]>(`/system/roles/${id}/menus`)
}

export function assignRoleMenus(id: number, menuIds: number[]) {
  return request.post(`/system/roles/${id}/menus`, { menuIds })
}
