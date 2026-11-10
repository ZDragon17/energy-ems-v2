import request from './request'

/** 后端 LoginReq：用户名 + 密码 */
export interface LoginParams {
  username: string
  password: string
}

/** 后端 CurrentUserVO（phone/email 可能为空，后端不返回空字段） */
export interface UserInfo {
  id: number
  username: string
  nickname?: string
  phone?: string
  email?: string
  tenantId?: number
  /** 首登/管理员重置后待改密（V55）：App 无改密页，据此提醒引导去 Web 端修改 */
  mustChangePassword?: boolean
}

/** 后端 LoginVO */
export interface LoginResult {
  token: string
  user: UserInfo
  permissions?: string[]
  roles: string[]
  modules: string[]
}

/** POST /api/auth/login（匿名放行） */
export function loginApi(params: LoginParams) {
  return request<LoginResult>({
    url: '/auth/login',
    method: 'POST',
    data: { ...params },
    auth: false
  })
}

/** GET /api/auth/me 当前登录用户 */
export function getMeApi() {
  return request<UserInfo>({ url: '/auth/me' })
}

/** POST /api/auth/logout */
export function logoutApi() {
  return request<void>({ url: '/auth/logout', method: 'POST' })
}
