import request from './request'

export interface LoginPayload {
  username: string
  password: string
}

/** 当前登录用户基本信息（后端 CurrentUserVO） */
export interface AuthUser {
  id: number
  username: string
  nickname?: string
  /** 手机号（脱敏） */
  phone?: string
  email?: string
  tenantId?: number
  /** 可见站点 ID 集合（null=超管全量；空数组=未绑定任何站点） */
  visibleSiteIds?: number[] | null
}

/** 后端真实 LoginVO：token + 用户信息 + 权限码/角色码/功能模块 */
export interface LoginResult {
  token: string
  user: AuthUser
  /** 权限码集合（如 system:user:list） */
  permissions?: string[]
  /** 用户角色码（如 SUPER_ADMIN），前端据此渲染管理入口 */
  roles?: string[]
  /** 开通的功能模块列表（白标裁剪用） */
  modules?: string[]
}

/** /auth/me 返回的 CurrentUserVO（后端已回填 roles/modules，供会话恢复重建快照） */
export interface CurrentUser extends AuthUser {
  roles?: string[]
  modules?: string[]
  /** 首登/管理员重置后待改密（V55） */
  mustChangePassword?: boolean
}

export function login(data: LoginPayload) {
  return request.post<unknown, LoginResult>('/auth/login', data)
}

export function logout() {
  return request.post('/auth/logout')
}

/** /auth/profile 路径不存在（404），后端真实路由为 /auth/me，返回 CurrentUserVO */
export function getProfile() {
  return request.get<unknown, CurrentUser>('/auth/me')
}

/** 修改当前用户密码（个人中心；需原密码） */
export function changePassword(data: { oldPassword: string; newPassword: string }) {
  return request.post<void>('/auth/password', data)
}

/** 更新当前用户个人信息（个人中心；null 字段不更新） */
export function updateProfile(data: { nickname?: string; phone?: string; email?: string }) {
  return request.put<void>('/auth/profile', data)
}
