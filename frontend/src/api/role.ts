import request from './request'
import type { PageResult } from './site'

/** 对应后端 RoleVO */
export interface RoleRow {
  id: number
  code: string
  name: string
  remark?: string
  /** 平台全视角：所属租户（ID + 名称；PLATFORM 全局角色 tenantName=平台） */
  tenantId?: number
  tenantName?: string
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
  /** 授权已过期（后端 visibleMenuTree 标记）：菜单禁用 + 路由守卫直访拦截 */
  locked?: boolean
  children?: MenuNode[]
}

export interface RolePage extends PageResult<RoleRow> {}

/** 角色分页（平台侧 /system/roles；org=true 走租户自服务 /api/org/roles） */
export function listRoles(params: { pageNum: number; pageSize: number; name?: string }, org = false) {
  return request.get<unknown, RolePage>((org ? '/org' : '/system') + '/roles', { params })
}

export function createRole(data: { code: string; name: string; remark?: string }, org = false) {
  return request.post((org ? '/org' : '/system') + '/roles', data)
}

export function updateRole(id: number, data: { code: string; name: string; remark?: string }, org = false) {
  return request.put((org ? '/org' : '/system') + `/roles/${id}`, data)
}

export function deleteRole(id: number, org = false) {
  return request.delete((org ? '/org' : '/system') + `/roles/${id}`)
}

/** 全量菜单树（SUPER_ADMIN/admin 可读） */
export function listMenuTree() {
  return request.get<unknown, MenuNode[]>('/system/menus')
}

/** 角色已分配菜单ID（全量覆盖语义）；org=true 走租户自服务 */
export function getRoleMenus(id: number, org = false) {
  return request.get<unknown, number[]>((org ? '/org' : '/system') + `/roles/${id}/menus`)
}

export function assignRoleMenus(id: number, menuIds: number[], org = false) {
  return request.post((org ? '/org' : '/system') + `/roles/${id}/menus`, { menuIds })
}

/** 当前用户可见菜单页路径（租户模块 ∩ 角色菜单，空分配继承租户全量） */
export function getMyMenus() {
  return request.get<unknown, string[]>('/system/users/me/menus')
}

/** 当前用户可见菜单树（M/C 两级，服务端已按可见性剪枝）——侧边栏渲染来源 */
export function getMyMenuTree() {
  return request.get<unknown, MenuNode[]>('/system/users/me/menu-tree')
}
