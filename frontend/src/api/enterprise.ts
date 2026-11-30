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
