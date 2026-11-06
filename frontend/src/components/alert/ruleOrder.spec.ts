import { describe, expect, it } from 'vitest'
import type { AlertRule } from '@/api/alertRule'
import { buildOrder, siteOrderOf } from './ruleOrder'

/** siteId=null → 「全部站点」（后端 JSON 省略该字段，即 undefined） */
const rule = (id: number, siteId: number | null, enabled = 1) =>
  ({ id, siteId: siteId ?? undefined, enabled }) as AlertRule

// 演示库规则：全部站点 204/205/203，龙岗 202 站 206/202，宝安 200 站 201/200（输入顺序不影响结果）
const demo = [
  rule(204, null),
  rule(205, null),
  rule(203, null),
  rule(206, 202),
  rule(202, 202),
  rule(201, 200),
  rule(200, 200)
]

describe('siteOrderOf', () => {
  it('按首次出现排站点泳道，「全部站点」不计入', () => {
    expect(siteOrderOf(demo)).toEqual([202, 200])
  })
})

describe('buildOrder', () => {
  it('泳道内调序：站点桶在前，「全部站点」桶恒在最后', () => {
    // 把 soc<20(203) 拖到 temperature>45(204) 之前
    expect(buildOrder(demo, 203, null, 204, null)).toEqual([206, 202, 201, 200, 203, 204, 205])
  })

  it('改绑到无规则站点：新站点桶追加在已有站点之后、「全部站点」之前', () => {
    expect(buildOrder(demo, 206, 201, null, null)).toEqual([202, 201, 200, 206, 204, 205, 203])
  })

  it('从站点改为全部站点：落在泳道末尾时插到前一条可见规则之后', () => {
    expect(buildOrder(demo, 206, null, null, 203)).toEqual([202, 201, 200, 204, 205, 203, 206])
  })

  it('「仅看启用」隐藏的规则保留在全量顺序中且相对位置不变', () => {
    const rules = [rule(1, 9), rule(2, 9, 0), rule(3, 9)]
    // 可见 [1, 3]：把 3 拖到 1 之前
    expect(buildOrder(rules, 3, 9, 1, null)).toEqual([3, 1, 2])
    // 把 1 拖到可见末尾（3 之后）
    expect(buildOrder(rules, 1, 9, null, 3)).toEqual([2, 3, 1])
  })

  it('被拖规则不存在时原样返回', () => {
    expect(buildOrder(demo, 999, null, null, null)).toEqual(demo.map((r) => r.id))
  })
})
