import { test, expect, type Response } from '@playwright/test'
import { login } from './helpers'

/**
 * R133 UI 面健康巡检：登录后遍历主路由，收集 console error 与失败请求。
 * 检查页面渲染、未捕获异常与 HTTP 错误。已知的 AI 配置缺失必须显示处理提示。
 */
const ROUTES: Array<[string, string]> = [
  ['/platform', '平台概览'],
  ['/platform/tenants', '租户管理'],
  ['/strategy/energy-storage', '储能策略'],
  ['/energy/analysis', '能耗分析'],
  ['/revenue/report', '收益报表'],
  ['/compute/points', '计算点位'],
  ['/alert/center', '告警中心'],
  ['/alert/rules', '告警规则'],
  ['/workorders', '工单'],
  ['/asset/sites', '站点管理'],
  ['/asset/devices', '设备台账'],
  ['/asset/tariff', '电价方案'],
  ['/asset/wizard', '接入向导'],
  ['/admin/licenses', '模块授权'],
  ['/admin/users', '用户管理'],
  ['/admin/roles', '角色管理'],
  ['/admin/menus', '菜单管理'],
  ['/admin/alert-templates', '告警模板'],
  ['/admin/tariff-templates', '费率模板'],
  ['/admin/operation-logs', '操作日志'],
  ['/admin/products', '产品目录'],
  ['/admin/device-types', '设备类型'],
  ['/admin/manufacturers', '厂商管理'],
  ['/admin/ocpp', '充电桩(OCPP)'],
  ['/admin/enterprise-models', '企业领域模型'],
  ['/admin/domain-capabilities', '领域能力引擎'],
  ['/org/users', '组织用户'],
  ['/org/roles', '组织角色'],
  ['/org/user-sites', '用户站点绑定'],
  ['/reports', '自定义报表'],
  ['/carbon', '碳排管理'],
  ['/demand', '需量管理'],
  ['/oneline', '一次图设计器'],
  ['/oneline-view', '一次图运行态'],
  ['/bigscreen/designer', '大屏设计器'],
  ['/evcs/dashboard', '充电概览'],
  ['/evcs/chargers', '充电桩'],
  ['/evcs/storage', '充电储能'],
  ['/evcs/revenue', '充电收益'],
  ['/vpp/signing', 'VPP 签约'],
  ['/vpp/dispatch', 'VPP 调度'],
  ['/vpp/settlement', 'VPP 结算'],
  ['/scene', '场景选择'],
]
const EXPECTED_REJECTIONS: Record<string, [path: string, message: string]> = {
  '/strategy/energy-storage': ['/api/ai/dispatch/recommend', '请先在站点台账中填写储能额定功率'],
  '/energy/analysis': ['/api/ai/pv-forecast', '请先在站点台账中填写光伏装机容量']
}

test.describe('页面健康巡检', () => {
  for (const [route, name] of ROUTES) {
    test(`页面可达且无异常: ${name} ${route}`, async ({ page }) => {
      const consoleErrors: string[] = []
      const badResponses: string[] = []
      const businessResponses: Response[] = []
      const expected = EXPECTED_REJECTIONS[route]
      page.on('pageerror', (error) => consoleErrors.push(error.message))
      page.on('console', (msg) => {
        // Chromium 的资源加载日志由响应状态检查覆盖。
        if (msg.type() === 'error' && !msg.text().startsWith('Failed to load resource:')) {
          consoleErrors.push(msg.text().slice(0, 200))
        }
      })
      page.on('response', (res) => {
        const path = new URL(res.url()).pathname
        if (expected && path === expected[0] && res.status() === 422) businessResponses.push(res)
        else if (res.status() >= 400) badResponses.push(`${res.status()} ${path}`)
      })

      await login(page)
      await page.goto(route)
      // 给异步接口渲染留 2s
      await page.waitForTimeout(2000)

      // 白屏守卫：页面应有实际 DOM 内容（导航栏或卡片任一存在）
      const hasBody = await page.locator('body *').count()
      expect(hasBody, `${route} 疑似白屏`).toBeGreaterThan(10)

      // 过滤已知良性噪音：SSE 断连重试、ECharts resize 警告
      const realErrors = consoleErrors.filter(
        (e) => !e.includes('EventSource') && !e.includes('ResizeObserver') && !e.includes('favicon')
      )
      expect(realErrors, `${route} console 异常: ${realErrors.join(' | ')}`).toHaveLength(0)

      for (const res of businessResponses) {
        const body = (await res.json()) as { code: number; message: string }
        expect(body).toMatchObject({ code: 422, message: expected[1] })
        await expect(page.getByRole('alert').filter({ hasText: expected[1] })).toBeVisible()
      }
      expect(badResponses, `${route} HTTP 异常: ${badResponses.join(' | ')}`).toHaveLength(0)
    })
  }
})
