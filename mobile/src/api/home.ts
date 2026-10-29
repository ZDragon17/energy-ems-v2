import request from './request'

export interface HomeOverview {
  todayEnergy: number // 今日用电量 kWh
  todayRevenue: number // 今日收益 元
  soc: number // 储能 SOC %
  pvPower: number // 光伏功率 kW
}

export interface DayGeneration {
  date: string // MM-DD
  value: number // 发电量 kWh
}

export interface WeatherInfo {
  city: string
  temperature: number
  text: string
}

/** GET /api/home/overview */
export function getHomeOverview() {
  return request<HomeOverview>({ url: '/home/overview' })
}

/** GET /api/home/generation-7d */
export function getGeneration7d() {
  return request<DayGeneration[]>({ url: '/home/generation-7d' })
}

/** GET /api/home/weather */
export function getWeather() {
  return request<WeatherInfo>({ url: '/home/weather' })
}

/** POST /api/home/remote-action 一键充电/放电 */
export function remoteAction(action: 'charge' | 'discharge' | 'stop') {
  return request<void>({
    url: '/home/remote-action',
    method: 'POST',
    data: { action }
  })
}
