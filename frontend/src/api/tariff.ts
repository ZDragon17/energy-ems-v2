import request from './request'

export interface Tariff {
  id: number
  name: string
  peakPrice: number
  flatPrice: number
  valleyPrice: number
}

export function listTariffs() {
  return request.get<unknown, Tariff[]>('/tariff')
}

export function upsertTariff(data: Partial<Tariff>) {
  return request.post('/tariff', data)
}
