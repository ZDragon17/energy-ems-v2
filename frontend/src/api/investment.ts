import request from './request'

/** 对应后端 InvestmentResponse；initialInvestment / paybackMonths 为空时 message 说明原因 */
export interface InvestmentResult {
  siteId: number
  monthlyAverage: number | null
  initialInvestment: number | null
  message?: string | null
  paybackMonths: number | null
}

export function getInvestment(siteId: number) {
  return request.get<unknown, InvestmentResult>('/revenue/investment', { params: { siteId } })
}
