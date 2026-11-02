import { describe, expect, it } from 'vitest'
import {
  diffModels,
  isDiffEmpty,
  isValidIdent,
  parseThingModel,
  serializeThingModel,
  validateThingModelDraft,
  type ThingModel
} from './thingModel'

const model = (over: Partial<ThingModel> = {}): ThingModel => ({
  properties: [{ metric: 'activePower', name: '有功功率', unit: 'kW', dataType: 'number', enums: [] }],
  functions: [],
  events: [],
  ...over
})

describe('parseThingModel', () => {
  it('空串返回空模型', () => {
    expect(parseThingModel('  ')).toEqual({ ok: true, model: { properties: [], functions: [], events: [] } })
  })

  it('兼容旧字段 code/type 映射为 metric/dataType、事件 code 映射为 type', () => {
    const r = parseThingModel(
      JSON.stringify({ properties: [{ code: 'soc', type: 'number', name: 'SOC' }], events: [{ code: 'fault', name: '故障' }] })
    )
    expect(r.ok).toBe(true)
    if (!r.ok) return
    expect(r.model.properties[0]).toMatchObject({ metric: 'soc', dataType: 'number', unit: '', enums: [] })
    expect(r.model.events[0]).toMatchObject({ type: 'fault', name: '故障', level: '' })
  })

  it('结构损坏返回失败与错误信息', () => {
    const r = parseThingModel('{\n  "properties": [\n}')
    expect(r.ok).toBe(false)
    if (r.ok) return
    expect(r.message).not.toBe('')
  })
})

describe('serializeThingModel', () => {
  it('只输出已知字段，非枚举不带 enums，空分组省略', () => {
    const json = JSON.parse(serializeThingModel(model()))
    expect(json).toEqual({ properties: [{ metric: 'activePower', name: '有功功率', dataType: 'number', unit: 'kW' }] })
  })

  it('序列化后再解析与原模型一致（往返稳定）', () => {
    const m = model({ events: [{ type: 'overTemp', name: '过温', level: 'urgent' }] })
    const r = parseThingModel(serializeThingModel(m))
    expect(r.ok && r.model).toEqual(m)
  })
})

describe('validateThingModelDraft', () => {
  it('空模型报错', () => {
    expect(validateThingModelDraft(model({ properties: [] })).errors).toContain('至少需要配置一个属性、功能或事件')
  })

  it('非法、重复标识码阻塞；下划线只警告', () => {
    const r = validateThingModelDraft(
      model({
        properties: [
          { metric: '1abc', name: 'x', unit: '', dataType: 'number', enums: [] },
          { metric: 'pv_power', name: 'y', unit: '', dataType: 'number', enums: [] },
          { metric: 'pv_power', name: 'z', unit: '', dataType: 'number', enums: [] }
        ]
      })
    )
    expect(r.errors.some((e) => e.includes('「1abc」格式不合法'))).toBe(true)
    expect(r.errors).toContain('属性标识码重复：pv_power')
    expect(r.warnings.some((w) => w.includes('pv_power'))).toBe(true)
  })

  it('枚举属性缺枚举值报错', () => {
    const r = validateThingModelDraft(
      model({ properties: [{ metric: 'mode', name: '模式', unit: '', dataType: 'enum', enums: [] }] })
    )
    expect(r.errors).toContain('枚举属性「mode」至少需要一个枚举值')
  })

  it('合法模型无错误', () => {
    expect(validateThingModelDraft(model())).toEqual({ errors: [], warnings: [] })
  })
})

describe('diffModels', () => {
  it('首版全部计为新增', () => {
    const d = diffModels(null, model())
    expect(d.properties.added).toEqual(['activePower'])
    expect(isDiffEmpty(d)).toBe(false)
  })

  it('区分新增、删除、修改，相同模型差分为空', () => {
    const prev = model()
    const next = model({
      properties: [
        { metric: 'activePower', name: '有功功率', unit: 'W', dataType: 'number', enums: [] },
        { metric: 'soc', name: 'SOC', unit: '%', dataType: 'number', enums: [] }
      ]
    })
    const d = diffModels(prev, next)
    expect(d.properties).toEqual({ added: ['soc'], removed: [], changed: ['activePower'] })
    expect(diffModels(next, prev).properties.removed).toEqual(['soc'])
    expect(isDiffEmpty(diffModels(prev, model()))).toBe(true)
  })
})

describe('isValidIdent', () => {
  it.each([
    ['activePower', true],
    ['pv_power', true],
    ['1abc', false],
    ['a-b', false],
    ['', false]
  ])('%s → %s', (id, expected) => {
    expect(isValidIdent(id)).toBe(expected)
  })
})
