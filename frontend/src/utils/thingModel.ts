/**
 * 物模型草稿的纯逻辑：解析 / 序列化 / 校验 / 差分 / 品类模板。
 *
 * 字段口径以后端 ThingModelService.validate 为唯一事实源：
 * property 必带 metric/name/dataType，function 必带 code/name，event 必带 type/name。
 * V2 种子里 property/event 用的是旧字段（code/type），解析时兼容读取，序列化统一输出新口径，
 * 保证编辑器产出的 JSON 一定能通过后端校验；寄存器映射的 metric 也与 property.metric 对齐。
 */

export interface TmParam {
  code: string
  type: string
}

export interface TmProperty {
  metric: string
  name: string
  unit: string
  dataType: string
  /** dataType 为 enum 时的可选值列表 */
  enums: string[]
}

export interface TmFunction {
  code: string
  name: string
  params: TmParam[]
}

export interface TmEvent {
  type: string
  name: string
  level: string
}

export interface ThingModel {
  properties: TmProperty[]
  functions: TmFunction[]
  events: TmEvent[]
}

export const DATA_TYPES = ['number', 'string', 'boolean', 'enum'] as const
export const EVENT_LEVELS = ['info', 'important', 'urgent'] as const

export const DATA_TYPE_LABELS: Record<string, string> = {
  number: '数值',
  string: '字符串',
  boolean: '布尔',
  enum: '枚举'
}

export const EVENT_LEVEL_LABELS: Record<string, string> = {
  info: '信息',
  important: '重要',
  urgent: '紧急'
}

/** 标识码格式：字母开头，仅字母/数字/下划线（下划线在警告里提示改驼峰，不阻塞） */
const IDENT_RE = /^[A-Za-z][A-Za-z0-9_]*$/
const CAMEL_RE = /^[a-z][A-Za-z0-9]*$/

export function isValidIdent(id: string): boolean {
  return IDENT_RE.test(id)
}

export type ParseResult =
  | { ok: true; model: ThingModel }
  | { ok: false; message: string; line?: number }

/** 解析草稿 JSON；兼容旧字段（property 的 code/type、event 的 code），结构损坏返回行号 */
export function parseThingModel(raw: string): ParseResult {
  if (!raw || !raw.trim()) {
    return { ok: true, model: { properties: [], functions: [], events: [] } }
  }
  try {
    const root = JSON.parse(raw) as Record<string, unknown>
    return { ok: true, model: normalize(root) }
  } catch (e) {
    const message = e instanceof Error ? e.message : String(e)
    const m = /position (\d+)/i.exec(message)
    const line = m ? raw.slice(0, Number(m[1])).split('\n').length : undefined
    return { ok: false, message, line }
  }
}

function asArray(v: unknown): Record<string, unknown>[] {
  return Array.isArray(v) ? (v.filter((x) => x && typeof x === 'object') as Record<string, unknown>[]) : []
}

function str(v: unknown): string {
  return typeof v === 'string' ? v : v == null ? '' : String(v)
}

function normalize(root: Record<string, unknown>): ThingModel {
  return {
    properties: asArray(root.properties).map((p) => ({
      metric: str(p.metric ?? p.code),
      name: str(p.name),
      unit: str(p.unit),
      dataType: str(p.dataType ?? p.type),
      enums: Array.isArray(p.enums) ? p.enums.map(str) : []
    })),
    functions: asArray(root.functions).map((f) => ({
      code: str(f.code),
      name: str(f.name),
      params: asArray(f.params).map((p) => ({ code: str(p.code), type: str(p.type) }))
    })),
    events: asArray(root.events).map((e) => ({
      type: str(e.type ?? e.code),
      name: str(e.name),
      level: str(e.level)
    }))
  }
}

/** 序列化为后端口径的规范 JSON（仅保留已知字段，2 空格缩进） */
export function serializeThingModel(m: ThingModel): string {
  const out: Record<string, unknown> = {}
  if (m.properties.length) {
    out.properties = m.properties.map((p) => {
      const row: Record<string, unknown> = { metric: p.metric, name: p.name, dataType: p.dataType }
      if (p.unit) row.unit = p.unit
      if (p.dataType === 'enum' && p.enums.length) row.enums = p.enums
      return row
    })
  }
  if (m.functions.length) {
    out.functions = m.functions.map((f) => ({
      code: f.code,
      name: f.name,
      params: f.params.map((p) => ({ code: p.code, type: p.type }))
    }))
  }
  if (m.events.length) {
    out.events = m.events.map((e) => {
      const row: Record<string, unknown> = { type: e.type, name: e.name }
      if (e.level) row.level = e.level
      return row
    })
  }
  return JSON.stringify(out, null, 2)
}

/**
 * 草稿本地校验（发布前跑一遍，错误阻塞、警告仅提示）。
 * 后端仍会做结构校验与不兼容检查，这里提前拦截最常见问题。
 */
export function validateThingModelDraft(m: ThingModel): { errors: string[]; warnings: string[] } {
  const errors = new Set<string>()
  const warnings: string[] = []
  if (!m.properties.length && !m.functions.length && !m.events.length) {
    errors.add('至少需要配置一个属性、功能或事件')
  }
  checkIdents(m.properties.map((p) => p.metric), '属性', errors, warnings)
  for (const p of m.properties) {
    const tag = p.metric || '(未命名)'
    if (!p.name.trim()) errors.add(`属性「${tag}」缺少名称`)
    if (!p.dataType) errors.add(`属性「${tag}」未选择数据类型`)
    if (p.dataType === 'enum' && !p.enums.length) errors.add(`枚举属性「${tag}」至少需要一个枚举值`)
  }
  checkIdents(m.functions.map((f) => f.code), '功能', errors, warnings)
  for (const f of m.functions) {
    if (!f.name.trim()) errors.add(`功能「${f.code || '(未命名)'}」缺少名称`)
  }
  checkIdents(m.events.map((e) => e.type), '事件', errors, warnings)
  for (const e of m.events) {
    if (!e.name.trim()) errors.add(`事件「${e.type || '(未命名)'}」缺少名称`)
  }
  return { errors: [...errors], warnings }
}

function checkIdents(ids: string[], label: string, errors: Set<string>, warnings: string[]) {
  const seen = new Set<string>()
  for (const id of ids) {
    if (!id.trim()) {
      errors.add(`${label}标识码不能为空`)
      continue
    }
    if (!IDENT_RE.test(id)) {
      errors.add(`${label}标识码「${id}」格式不合法：需字母开头，仅含字母/数字`)
      continue
    }
    if (seen.has(id)) errors.add(`${label}标识码重复：${id}`)
    seen.add(id)
    if (!CAMEL_RE.test(id)) warnings.push(`${label}标识码「${id}」建议使用驼峰命名（如 activePower）`)
  }
}

export interface SectionDiff {
  added: string[]
  removed: string[]
  changed: string[]
}

export interface ModelDiff {
  properties: SectionDiff
  functions: SectionDiff
  events: SectionDiff
}

/** 相比上一版的指标级差分（标识码：属性 metric / 功能 code / 事件 type） */
export function diffModels(prev: ThingModel | null, next: ThingModel): ModelDiff {
  return {
    properties: diffSection(prev?.properties ?? [], next.properties, (p) => p.metric, (p) => JSON.stringify([p.name, p.unit, p.dataType, p.enums])),
    functions: diffSection(prev?.functions ?? [], next.functions, (f) => f.code, (f) => JSON.stringify([f.name, f.params])),
    events: diffSection(prev?.events ?? [], next.events, (e) => e.type, (e) => JSON.stringify([e.name, e.level]))
  }
}

export function isDiffEmpty(d: ModelDiff): boolean {
  const sections = [d.properties, d.functions, d.events]
  return sections.every((s) => !s.added.length && !s.removed.length && !s.changed.length)
}

function diffSection<T>(
  prev: T[],
  next: T[],
  idOf: (t: T) => string,
  bodyOf: (t: T) => string
): SectionDiff {
  const prevMap = new Map(prev.map((t) => [idOf(t), bodyOf(t)]))
  const nextMap = new Map(next.map((t) => [idOf(t), bodyOf(t)]))
  return {
    added: [...nextMap.keys()].filter((k) => !prevMap.has(k)),
    removed: [...prevMap.keys()].filter((k) => !nextMap.has(k)),
    changed: [...nextMap.keys()].filter((k) => prevMap.has(k) && prevMap.get(k) !== nextMap.get(k))
  }
}

export interface CategoryTemplate {
  category: string
  label: string
  model: ThingModel
}

/** 品类默认模板：内容与 V2 种子（V2__seed_data.sql 预置产品）的指标集对齐 */
export const CATEGORY_TEMPLATES: CategoryTemplate[] = [
  {
    category: 'pcs',
    label: '储能 PCS',
    model: {
      properties: [
        { metric: 'soc', name: '电池SOC', unit: '%', dataType: 'number', enums: [] },
        { metric: 'activePower', name: '有功功率', unit: 'kW', dataType: 'number', enums: [] },
        { metric: 'temperature', name: '电芯温度', unit: '℃', dataType: 'number', enums: [] },
        { metric: 'status', name: '运行状态', unit: '', dataType: 'string', enums: [] }
      ],
      functions: [
        { code: 'charge', name: '远程充电', params: [{ code: 'power', type: 'number' }] },
        { code: 'discharge', name: '远程放电', params: [{ code: 'power', type: 'number' }] },
        { code: 'stop', name: '停机', params: [] }
      ],
      events: [{ type: 'highTemp', name: '高温告警', level: 'urgent' }]
    }
  },
  {
    category: 'inverter',
    label: '光伏逆变器',
    model: {
      properties: [
        { metric: 'activePower', name: '有功功率', unit: 'kW', dataType: 'number', enums: [] },
        { metric: 'dailyGeneration', name: '日发电量', unit: 'kWh', dataType: 'number', enums: [] },
        { metric: 'temperature', name: '机内温度', unit: '℃', dataType: 'number', enums: [] }
      ],
      functions: [{ code: 'stop', name: '停机', params: [] }],
      events: [{ type: 'fault', name: '故障', level: 'urgent' }]
    }
  },
  {
    category: 'meter',
    label: '智能电表',
    model: {
      properties: [
        { metric: 'activePower', name: '有功功率', unit: 'kW', dataType: 'number', enums: [] },
        { metric: 'importKwh', name: '正向有功电能', unit: 'kWh', dataType: 'number', enums: [] },
        { metric: 'voltage', name: '电压', unit: 'V', dataType: 'number', enums: [] },
        { metric: 'current', name: '电流', unit: 'A', dataType: 'number', enums: [] }
      ],
      functions: [],
      events: []
    }
  },
  {
    category: 'charger',
    label: '直流充电桩',
    model: {
      properties: [
        { metric: 'power', name: '输出功率', unit: 'kW', dataType: 'number', enums: [] },
        { metric: 'sessionKwh', name: '本次充电量', unit: 'kWh', dataType: 'number', enums: [] },
        { metric: 'gunStatus', name: '枪状态', unit: '', dataType: 'string', enums: [] }
      ],
      functions: [
        { code: 'startCharge', name: '启动充电', params: [{ code: 'gun', type: 'number' }] },
        { code: 'stopCharge', name: '停止充电', params: [{ code: 'gun', type: 'number' }] }
      ],
      events: [{ type: 'gunError', name: '充电桩故障', level: 'important' }]
    }
  }
]
