import request from './request'

/** 白标配置（后端 WhiteLabelVO，接口 /api/white-label；无 copyright 字段） */
export interface WhiteLabelConfig {
  systemName: string
  logoUrl?: string
  loginBgUrl?: string
  faviconUrl?: string
}

export function getWhiteLabel() {
  return request.get<unknown, WhiteLabelConfig>('/white-label')
}

export function updateWhiteLabel(data: WhiteLabelConfig) {
  return request.put('/white-label', data)
}
