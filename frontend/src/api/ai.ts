import axios, { type AxiosResponseTransformer } from 'axios'
import request from './request'

/** 单点预测（后端 ForecastPoint）：hour 0-23，value 为功率 kW */
export interface ForecastPoint {
  hour: number
  value: number
}

/** 充放电建议（后端 DispatchOptimizer.Recommendation） */
export interface DispatchRecommendation {
  chargePlan: ForecastPoint[]
  dischargePlan: ForecastPoint[]
  /** 预期日套利收益（元） */
  expectedArbitrage: number
}

/**
 * 业务类错误（站点未配光伏容量/储能功率/电价方案、无遥测历史等）。
 * 与网络/HTTP 故障区分开：卡片内就地给出"去配置台账"引导，而不是弹全局 Toast。
 */
export class AiBusinessError extends Error {
  constructor(message: string) {
    super(message)
    this.name = 'AiBusinessError'
  }
}

const BIZ_ERROR_KEY = '__aiBizError'

/**
 * request.ts 的响应拦截器对业务错误信封一律 ElMessage.error 后 reject，且无静默开关。
 * 这里在拦截器之前（transformResponse）把 401/403 以外的业务错误信封改写成无 code 字段的标记对象，
 * 拦截器会原样放行，随后由 unwrap 抛 AiBusinessError。401/403 保持原路径（跳登录/越权提示）。
 */
const markBusinessError: AxiosResponseTransformer = (data: unknown) => {
  if (data && typeof data === 'object' && 'code' in data) {
    const env = data as { code?: number; message?: string }
    // 仅 422 视为业务错误（台账未配置/无数据等），401/403 走登录/越权分支，其余（500等）走网络/系统错误
    if (env.code === 422) {
      return { [BIZ_ERROR_KEY]: env.message || '请求失败' }
    }
  }
  return data
}

function aiGet<T>(url: string, siteId: number): Promise<T> {
  return request
    .get<unknown, unknown>(url, {
      params: { siteId },
      // 保留 axios 默认的 JSON 解析，再追加业务错误改写
      transformResponse: [
        ...(axios.defaults.transformResponse as AxiosResponseTransformer[]),
        markBusinessError
      ]
    })
    .then((payload) => {
      if (payload && typeof payload === 'object' && BIZ_ERROR_KEY in payload) {
        throw new AiBusinessError((payload as Record<string, string>)[BIZ_ERROR_KEY])
      }
      return payload as T
    })
}

/** 光伏 24 点功率预测（容量取站点台账 pv_capacity_kw） */
export function getPvForecast(siteId: number) {
  return aiGet<ForecastPoint[]>('/ai/pv-forecast', siteId)
}

/** 负荷 24 点预测（近 7 天遥测同小时均值） */
export function getLoadForecast(siteId: number) {
  return aiGet<ForecastPoint[]>('/ai/load-forecast', siteId)
}

/** 谷充峰放调度建议（时段/价差来自生效分时电价，功率来自站点台账） */
export function getDispatchRecommend(siteId: number) {
  return aiGet<DispatchRecommendation>('/ai/dispatch/recommend', siteId)
}
