import request from './request'

/**
 * 站点运行模式（策略）切换。
 * 后端没有模式列表接口：模式编码与 Web 端 StrategyPanel.vue 保持一致，
 * 后端按 strategy_mode 表校验（未知/停用编码会被拒绝并返回 message）。
 */
export const STRATEGY_MODES = [
  { mode: 'STANDARD_ARBITRAGE', name: '标准套利', desc: '峰谷价差自动充放电' },
  { mode: 'DEMAND_PROTECTION', name: '需量保护', desc: '削峰填谷，控制最大需量' },
  { mode: 'BACKUP_POWER', name: '备用电源', desc: '市电中断时自动切换' },
  { mode: 'CHARGE_FIRST', name: '充电优先', desc: '优先满充，保障备电' }
] as const

export type StrategyModeCode = (typeof STRATEGY_MODES)[number]['mode']

/** GET /api/devices/{id}/strategy 返回体；站点从未下发时 data 为 null */
export interface CurrentStrategy {
  mode: string
  modeName?: string
  versionNo?: number
  status?: string
  canaryPct?: number
  updateTime?: string
}

export function getCurrentStrategy(deviceId: number) {
  return request<CurrentStrategy | null>({ url: `/devices/${deviceId}/strategy` })
}

/** PUT /api/devices/strategy：发布站点级策略新版本（仅管理员，后端 SaCheckRole 校验） */
export function dispatchStrategy(deviceId: number, mode: StrategyModeCode) {
  return request<unknown>({ url: '/devices/strategy', method: 'PUT', data: { deviceId, mode } })
}
