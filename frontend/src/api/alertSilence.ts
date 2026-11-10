import request from './request'

/** 静默时长档位（分钟）：与告警值班常用粒度对齐 */
export const SILENCE_OPTIONS = [
  { label: '30 分钟', value: 30 },
  { label: '2 小时', value: 120 },
  { label: '8 小时', value: 480 },
  { label: '24 小时', value: 1440 }
] as const

/** 开启静默（管理员）：期间该规则不再产生新告警 */
export function silenceRule(ruleId: number, minutes: number) {
  return request.post('/alert/silence', { ruleId, minutes })
}

/** 当前静默中的规则ID列表 */
export function listActiveSilence() {
  return request.get<unknown, number[]>('/alert/silence/active')
}

/** 提前解除静默（管理员）：不必等 TTL 到期 */
export function clearSilence(ruleId: number) {
  return request.post(`/alert/silence/${ruleId}/clear`)
}
