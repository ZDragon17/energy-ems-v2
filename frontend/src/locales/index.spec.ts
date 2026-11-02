import { beforeEach, describe, expect, it } from 'vitest'
import { locale, setLocale, t, type Locale } from './index'

describe('t', () => {
  beforeEach(() => {
    localStorage.clear()
    setLocale('zh-CN')
  })

  it('命中当前语言包', () => {
    expect(t('app.title')).toBe('工商业能源管理系统')
    setLocale('en')
    expect(t('app.title')).toBe('Commercial Energy Management System')
  })

  it('替换全部同名占位符参数', () => {
    expect(t('common.total', { n: 12 })).toBe('共 12 条')
    setLocale('en')
    expect(t('common.total', { n: 3 })).toBe('3 items in total')
  })

  it('未命中任何语言包返回 key 本身（漏译不显示空白）', () => {
    expect(t('no.such.key')).toBe('no.such.key')
  })

  it('切换语言持久化，未注册语言忽略', () => {
    setLocale('en')
    expect(localStorage.getItem('ems.locale')).toBe('en')
    setLocale('fr' as Locale)
    expect(locale.value).toBe('en')
  })
})
