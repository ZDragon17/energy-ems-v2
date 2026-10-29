# 工商业能源管理系统 - Web 前端（P0）

基于 **Vue 3 + Vite + TypeScript + Element Plus + ECharts + Pinia + Vue Router** 的工商业能源管理系统 Web 端。

> 本目录是 energy-ems-v2 新前端工程，与旧的 `D:\orcaworkspaces\energy-ems-web`（RuoYi 前端）相互独立，请勿混用。

## 技术栈

- Vue 3.5（Composition API，统一 `<script setup lang="ts">`）
- Vite 5
- TypeScript 5
- Vue Router 4
- Pinia 2
- Element Plus 2（通过 `unplugin-auto-import` / `unplugin-vue-components` 自动按需引入）
- ECharts 5
- Axios 统一封装，`baseURL=/api`，请求头自动带 `Authorization: Bearer <token>`，401 自动跳登录

## 快速开始

```bash
cd D:\orcaworkspaces\energy-ems-v2\frontend
npm install
npm run dev
```

启动后浏览器访问 <http://localhost:5173>。

开发环境下 `/api/*` 会被 Vite 代理到 `http://localhost:8080`（后端地址，可在 `vite.config.ts` 中调整）。

### 其它命令

```bash
npm run build      # 类型检查 + 生产构建
npm run preview    # 本地预览生产构建
npm run lint       # ESLint 自动修复
npm run format     # Prettier 格式化
```

## 目录结构

```
frontend/
  package.json
  vite.config.ts
  tsconfig.json / tsconfig.node.json
  index.html
  .eslintrc.cjs / .prettierrc.json
  .env.development
  README.md
  src/
    main.ts
    App.vue
    env.d.ts
    styles/index.css
    router/index.ts
    stores/user.ts          # 登录态 / 角色
    stores/app.ts           # 白标 / 侧边栏折叠
    api/
      request.ts            # axios 实例 + 拦截器
      auth.ts               # 登录 / 登出 / 资料
      site.ts               # 白标 + 站点 CRUD
      device.ts             # 设备 CRUD + 策略下发
      tariff.ts             # 电价
      billing.ts            # 月收益 / 构成 / 导出
      alert.ts              # 告警列表 / 确认 / 恢复
      revenue.ts            # 首页概览 / 功率曲线 / 电量构成
    layouts/BasicLayout.vue # 侧边栏 + 顶栏 + 内容区
    components/
      MetricCard.vue        # 概览指标卡
      TrendChart.vue        # ECharts 通用容器
    views/
      login/Login.vue
      dashboard/Index.vue
      strategy/EnergyStorageStrategy.vue
      energy/Analysis.vue
      revenue/Report.vue
      alert/Center.vue
      admin/Sites.vue
      admin/Devices.vue
      admin/Users.vue
      admin/OperationLogs.vue
```

## 路由清单

| 路径 | 页面 | 角色 |
| --- | --- | --- |
| `/login` | 登录页 | 公开 |
| `/dashboard` | 首页概览（4 指标 + 24h 功率曲线 + 峰平谷饼图） | 登录用户 |
| `/strategy/energy-storage` | 储能策略（4 模式卡片，PUT `/api/devices/strategy`） | 登录用户 |
| `/energy/analysis` | 能耗分析（车间用电柱状图，演示数据） | 登录用户 |
| `/revenue/report` | 收益报表（月收益柱图 + 构成饼图 + 导出） | 登录用户 |
| `/alert/center` | 告警中心（按 level 着色 Tag + 确认/恢复） | 登录用户 |
| `/admin/sites` | 站点管理 | admin |
| `/admin/devices` | 设备管理 | admin |
| `/admin/users` | 用户管理 | admin |
| `/admin/operation-logs` | 操作日志 | admin |

## 约定

- 所有金额 / 电量统一 `toFixed(2)` 后展示。
- Token 存于 `localStorage` key = `ems_token`；用户信息 key = `ems_user`。
- 白标信息在布局挂载时调用 `GET /api/white-label/public` 拉取，失败则回落到默认系统名「工商业能源管理系统」。
- 401 响应会自动清除 token 并跳转 `/login`。
- 金额导出接口 `GET /api/billing/export/monthly` 以 blob 下载，前端触发浏览器保存为 `monthly-report-<ts>.xlsx`。
