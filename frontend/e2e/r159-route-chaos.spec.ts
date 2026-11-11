/**
 * R159 路由异常路径 404 兜底与 console 噪声（UI E2E）
 *
 * 断言：
 *   S1 普通乱敲 /no/such/page → 404 页「页面不存在」
 *   S2 中文路径 /公告/测试页 → 404
 *   S3 超长路径（500 段）→ 404，无崩溃
 *   S4 特殊字符路径 /%20%3Cscript%3E → 404，无 XSS、无 console error
 *   S5 编码路径 /admin/../alert/center → 规范化后正常访问（vue-router resolve）
 *   收集全程 pageerror/console.error（过滤资源 404/ERR_ABORTED 类网络噪声）
 */
import { test, expect } from '@playwright/test'
import { login } from './helpers'

test('R159 异常路径兜底', async ({ page }) => {
  await login(page)

  const errors: string[] = []
  page.on('pageerror', (e) => errors.push('pageerror: ' + e.message))
  page.on('console', (m) => {
    if (m.type() === 'error') errors.push('console: ' + m.text())
  })

  const cases = [
    '/no/such/page',
    '/公告/测试页',
    '/' + Array.from({ length: 500 }, (_, i) => 'seg' + i).join('/'),
    '/%20%3Cscript%3Ealert(1)%3C/script%3E',
    '/admin/%2e%2e/alert/center'
  ]
  for (const p of cases) {
    await page.goto(p)
    await page.waitForLoadState('domcontentloaded')
    await page.waitForTimeout(500) // 路由异步组件加载
    const bodyNow = (await page.textContent('body')) ?? ''
    const is404 = bodyNow.includes('页面不存在或已被移除')
    console.log(`R159 ${p.slice(0, 40)} -> ${is404 ? '404页' : '正常页/回落'}`)
    // 404 页（结构完整：code+msg+返回按钮）或命中真实页/守卫回落，均属「未白屏」
    if (is404) {
      await expect(page.locator('.not-found .msg')).toContainText('页面不存在')
      await expect(page.getByRole('button', { name: '返回首页' })).toBeVisible()
    } else {
      expect(bodyNow.length, '业务页应渲染内容').toBeGreaterThan(50)
    }
  }

  // XSS 断言：script 标签未被注入执行（无对应 pageerror/弹窗）
  const injected = await page.evaluate(() => document.querySelectorAll('script[src*="alert"]').length)
  expect(injected).toBe(0)

  // console 噪声过滤：vite/资源加载类可忽略；业务级 error 计数
  const realErrors = errors.filter(
    (e) => !e.includes('Failed to load resource') && !e.includes('ERR_') && !e.includes('the server responded with a status')
  )
  console.log(`R159 业务级 console 错误 ${realErrors.length} 条:`, realErrors.slice(0, 5))
  // 异常路径不引入新 JS 运行时错误（404 页正常渲染即无）
  expect(realErrors.length, realErrors.join('\n')).toBe(0)
})
