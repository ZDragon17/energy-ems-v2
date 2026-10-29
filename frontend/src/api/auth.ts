import request from './request'

export interface LoginPayload {
  username: string
  password: string
}

export interface LoginResult {
  token: string
  username: string
  role: string
  nickname?: string
}

export function login(data: LoginPayload) {
  return request.post<unknown, LoginResult>('/auth/login', data)
}

export function logout() {
  return request.post('/auth/logout')
}

export function getProfile() {
  return request.get<unknown, LoginResult>('/auth/profile')
}
