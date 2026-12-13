import request from './request'

export interface DomainTypeCatalogItem {
  domain: string
  kind: 'object' | 'relation' | 'rule' | 'event'
  typeCode: string
  description: string
}

export interface DomainObject {
  id?: number
  siteId: number
  domain: string
  objectType: string
  code: string
  name: string
  attributes: Record<string, unknown>
  status?: string
  version?: number
}

export interface DomainRelation {
  id?: number
  domain: string
  relationType: string
  fromObjectId: number
  toObjectId: number
  attributes: Record<string, unknown>
  validFrom?: string
  validTo?: string
}

export interface DomainRule {
  id?: number
  siteId: number
  domain: string
  ruleType: string
  code: string
  name: string
  expression: Record<string, unknown>
  severity?: string
  enabled?: boolean
}

export interface DomainEvent {
  id?: number
  siteId: number
  domain: string
  eventType: string
  objectId?: number
  eventKey: string
  payload: Record<string, unknown>
}

export function listDomainCatalog(domain?: string, kind?: string) {
  return request.get<unknown, DomainTypeCatalogItem[]>('/enterprise/catalog', { params: { domain, kind } })
}

export function listDomainObjects(params: {
  domain?: string
  objectType?: string
  siteId: number
  page?: number
  size?: number
}) {
  return request.get<unknown, { records: DomainObject[]; total: number }>('/enterprise/objects', { params })
}

export function saveDomainObject(data: DomainObject, version?: number) {
  const path = data.id ? `/enterprise/objects/${data.id}${version === undefined ? '' : `?expectedVersion=${version}`}` : '/enterprise/objects'
  return data.id ? request.put<unknown, DomainObject>(path, data) : request.post<unknown, DomainObject>(path, data)
}

export function acceptOtaChunk(sessionId: number, offset: number, length: number) {
  return request.post<unknown, OtaSession>(`/enterprise/ota/sessions/${sessionId}/chunks`,
          { offset, length })
}

export function verifyOtaSession(sessionId: number, computedSha256: string) {
  return request.post<unknown, OtaSession>(`/enterprise/ota/sessions/${sessionId}/verify`,
          { computedSha256 })
}

export function completeOtaSession(sessionId: number) {
  return request.post<unknown, OtaSession>(`/enterprise/ota/sessions/${sessionId}/complete`)
}

export function rollbackOtaSession(sessionId: number, data: {
  successRate: number
  latencyPenaltyMs: number
  minSuccessRate?: number
  maxLatencyPenaltyMs?: number
}) {
  return request.post<unknown, OtaSession>(`/enterprise/ota/sessions/${sessionId}/rollback`, data)
}

export function getOtaResumeOffset(sessionId: number) {
  return request.get<unknown, { resumeOffset: number }>(`/enterprise/ota/sessions/${sessionId}/resume`)
}

export function reverseGlEntry(data: {
  siteId: number
  period: string
  entryNo: string
  entryDate: string
  reason: string
}) {
  return request.post<unknown, GlEntry[]>('/enterprise/finance/entries/reversal', data)
}

export function resolveDataQualityFinding(id: number, status: string, resolution?: string) {
  return request.put<unknown, DataQualityFinding>(`/enterprise/data-quality/findings/${id}/resolve`,
          {}, { params: { status, resolution } })
}

export function nextFeatureVersion(siteId: number, featureCode: string) {
  return request.get<unknown, Record<string, unknown>>('/enterprise/ai/features/version',
          { params: { siteId, featureCode } })
}

export function completeSyncJob(jobId: number, success: boolean, httpStatus = 200, networkError = false) {
  return request.post<unknown, IntegrationSyncJob>(`/enterprise/integration/jobs/${jobId}/complete`,
          {}, { params: { success, httpStatus, networkError } })
}

export function verifyIntegrationCallback(data: {
  secret: string
  timestamp: number
  payload: string
  signature: string
}) {
  return request.post<unknown, Record<string, unknown>>('/enterprise/integration/callbacks/verify', data)
}

export function saveDomainRelation(data: DomainRelation) {
  return data.id
    ? request.put<unknown, DomainRelation>(`/enterprise/relations/${data.id}`, data)
    : request.post<unknown, DomainRelation>('/enterprise/relations', data)
}

export function saveDomainRule(data: DomainRule) {
  return data.id
    ? request.put<unknown, DomainRule>(`/enterprise/rules/${data.id}`, data)
    : request.post<unknown, DomainRule>('/enterprise/rules', data)
}

export function recordDomainEvent(data: DomainEvent) {
  return request.post<unknown, DomainEvent>('/enterprise/events', data)
}

export interface MarketClearing {
  id?: number
  siteId: number
  period: string
  market: string
  product: string
  baselineMethod: string
  highX?: number
  /** 请求：基线样本 */
  baselineSamples?: number[]
  scheduledKwh: number
  measuredKwh: number
  deadbandKwh: number
  penaltyCoefficient: number
  capacityObligationKw?: number
  capacityPricePerKw?: number
  /** 响应：清算结果 */
  baselineKwh?: number
  deviationKwh?: number
  deviationRate?: number
  assessmentKwh?: number
  penaltyAmount?: number
  capacityPayment?: number
  algorithmVersion?: string
}

export interface GlEntry {
  id?: number
  entryNo: string
  accountCode: string
  direction: string
  amount: number
  baseAmount?: number
  status?: string
}

export interface OtaSession {
  id?: number
  sn: string
  firmwareCode: string
  version: string
  totalSize: number
  transferredBytes: number
  resumeOffset: number
  status: string
}

export interface DataQualityFinding {
  id?: number
  metric: string
  kind: string
  severity: string
  status: string
  deviationScore?: number
}

export interface IntegrationSyncJob {
  id?: number
  systemCode: string
  resource: string
  idempotencyKey: string
  status: string
  attempts?: number
  nextRetryAt?: string
  lastError?: string
}

export function clearMarket(data: MarketClearing) {
  return request.post<unknown, MarketClearing>('/enterprise/market/clearings', data)
}

export function listMarketClearings(siteId: number, period: string) {
  return request.get<unknown, MarketClearing[]>('/enterprise/market/clearings', { params: { siteId, period } })
}

export function createGlAccount(data: { code: string; name: string; accountType: string }) {
  return request.post<unknown, unknown>('/enterprise/finance/accounts', data)
}

export function listGlAccounts(params?: { siteId?: number; page?: number; size?: number }) {
  return request.get<unknown, unknown[]>('/enterprise/finance/accounts', { params })
}

export function openGlPeriod(siteId: number, period: string) {
  return request.post<unknown, unknown>('/enterprise/finance/periods', {}, { params: { siteId, period } })
}

export function closeGlPeriod(siteId: number, period: string) {
  return request.post<unknown, unknown>('/enterprise/finance/periods/close', {}, { params: { siteId, period } })
}

export function postGlEntry(data: Record<string, unknown>) {
  return request.post<unknown, GlEntry[]>('/enterprise/finance/entries', data)
}

export function listGlEntries(siteId: number, period: string) {
  return request.get<unknown, GlEntry[]>('/enterprise/finance/entries', { params: { siteId, period } })
}

export function planOtaSession(data: Record<string, unknown>) {
  return request.post<unknown, OtaSession>('/enterprise/ota/sessions', data)
}

export function listOtaSessions(siteId: number, sn: string) {
  return request.get<unknown, OtaSession[]>('/enterprise/ota/sessions', { params: { siteId, sn } })
}

export function detectDataQuality(data: Record<string, unknown>) {
  return request.post<unknown, DataQualityFinding>('/enterprise/data-quality/findings', data)
}

export function listDataQualityFindings(siteId: number) {
  return request.get<unknown, DataQualityFinding[]>('/enterprise/data-quality/findings', { params: { siteId } })
}

export function computeEnergyBalance(data: Record<string, unknown>) {
  return request.post<unknown, Record<string, unknown>>('/enterprise/energy/balance', data)
}

export function transitionTraining(data: Record<string, unknown>) {
  return request.post<unknown, Record<string, unknown>>('/enterprise/ai/training/transition', data)
}

export function assignExperiment(data: Record<string, unknown>) {
  return request.post<unknown, Record<string, unknown>>('/enterprise/ai/experiments/assign', data)
}

export function monitorModelDrift(data: Record<string, unknown>) {
  return request.post<unknown, Record<string, unknown>>('/enterprise/ai/models/drift', data)
}

export function createSyncJob(data: Record<string, unknown>) {
  return request.post<unknown, IntegrationSyncJob>('/enterprise/integration/jobs', data)
}

export function listSyncJobs(siteId: number, systemCode?: string) {
  return request.get<unknown, IntegrationSyncJob[]>('/enterprise/integration/jobs', { params: { siteId, systemCode } })
}

export function checkInterlock(siteId: number, deviceId?: number) {
  return request.get<unknown, Record<string, unknown>>('/enterprise/control/interlock/check', { params: { siteId, deviceId } })
}
