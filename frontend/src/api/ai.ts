import axios, { type AxiosResponseTransformer } from 'axios'
import request from './request'

/** 单点预测（后端 ForecastPoint）：hour 0-23，value 为功率 kW */
export interface ForecastPoint {
  hour: number
  value: number
}

/** 预测结果（后端 ForecastResult）：带口径说明 */
export interface ForecastResult {
  targetDate: string
  points: ForecastPoint[]
  /** weekday-weighted / weekend-weighted / recent-weighted / history-calibrated / theoretical */
  basis: string
  sampleDays: number
}

/** 预测回测准确率（后端 AccuracyReport） */
export interface AccuracyReport {
  targetDate: string
  loadMape: number | null
  loadBasis: string
  loadHours: number
  pvMape: number | null
  pvBasis: string | null
  pvHours: number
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
      // 422 业务错误现在带真实 HTTP 状态：放行进成功分支，交给 markBusinessError 改写后由 unwrap 抛 AiBusinessError
      validateStatus: (status: number) => (status >= 200 && status < 300) || status === 422,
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

/** 光伏 24 点功率预测（容量取站点台账 pv_capacity_kw，历史实发校准不足时退回理论曲线） */
export function getPvForecast(siteId: number) {
  return aiGet<ForecastResult>('/ai/pv-forecast', siteId)
}

/** 负荷 24 点预测（遥测逐日逐小时同日型加权） */
export function getLoadForecast(siteId: number) {
  return aiGet<ForecastResult>('/ai/load-forecast', siteId)
}

/** 预测回测准确率（用昨天之前的数据预测昨天，与昨天实测对比 MAPE） */
export function getForecastAccuracy(siteId: number) {
  return aiGet<AccuracyReport>('/ai/forecast/accuracy', siteId)
}

/** 谷充峰放调度建议（时段/价差来自生效分时电价，按净负荷封顶放电） */
export function getDispatchRecommend(siteId: number) {
  return aiGet<DispatchRecommendation>('/ai/dispatch/recommend', siteId)
}

/** AI 运营诊断结果（后端 InsightService.Insight） */
export interface AiInsight {
  enabled: boolean
  model: string | null
  generatedAt: string
  content: string
  facts: Record<string, unknown>
}

/**
 * AI 运营诊断（大模型基于站点事实表生成）。
 * POST 因每次调用消耗模型额度；refresh=true 跳过 10 分钟缓存。
 * 未启用大模型时后端返回 enabled=false + 提示语（非错误），这里照常 resolve。
 */
export async function getAiInsight(siteId: number, refresh = false): Promise<AiInsight> {
  return request.post<unknown, AiInsight>('/ai/insight', null, { params: { siteId, refresh } })
}
