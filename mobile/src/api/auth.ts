import request from './request'

export interface LoginParams {
  phone: string
  password: string
}

export interface LoginResult {
  token: string
  user: {
    id: string
    nickname: string
    phone: string
    avatar?: string
  }
}

export interface UserInfo {
  id: string
  nickname: string
  phone: string
  avatar?: string
}

/** POST /api/auth/login */
export function loginApi(params: LoginParams) {
  return request<LoginResult>({
    url: '/auth/login',
    method: 'POST',
    data: params,
    auth: false
  })
}

/** GET /api/auth/profile */
export function getProfileApi() {
  return request<UserInfo>({ url: '/auth/profile' })
}

/** POST /api/auth/logout */
export function logoutApi() {
  return request<void>({ url: '/auth/logout', method: 'POST' })
}
