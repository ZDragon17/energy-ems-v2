# 移动端 App（mobile）

基于 **uni-app + Vue3 + TypeScript + Vite + Pinia** 的储能电站移动管理端，对接 energy-ems-v2 后端（Spring Boot, 端口 8081）。

## 技术栈

- uni-app（Vue3 `script setup` + TypeScript）
- 状态管理：Pinia
- 请求：uni.request 统一封装（H5 走 vite 代理同源免 CORS；小程序直连绝对地址）
- 图表：纯 div/conic-gradient 实现，无第三方图表依赖

## 目录结构

```
mobile/
├── vite.config.ts            # H5 dev proxy：/api → http://localhost:8081
├── src/
│   ├── env.d.ts
│   ├── main.ts               # 入口（createSSRApp + Pinia）
│   ├── pages.json            # 路由 + tabBar
│   ├── api/
│   │   ├── request.ts        # uni.request 封装 / token 注入 / 401 跳转
│   │   ├── auth.ts           # POST /api/auth/login、/me、/logout
│   │   ├── home.ts           # GET /api/revenue/overview、/api/revenue/power-curve
│   │   ├── device.ts         # GET /api/devices、/api/devices/{id}/state、/products
│   │   ├── revenue.ts        # GET /api/revenue/daily、/api/billing/monthly、/api/sites
│   │   ├── alert.ts          # GET /api/alert/records、POST /{id}/ack
│   │   └── strategy.ts       # GET /api/devices/{id}/strategy、PUT /api/devices/strategy
│   ├── components/
│   │   ├── StrategySwitch.vue # 站点运行模式切换（策略版本发布）
│   │   └── AppSwitch.vue     # 内置 switch 包装（规避 vue-tsc SVG 误判）
│   ├── stores/user.ts        # token、角色、登录/登出、手机号脱敏
│   └── pages/
│       ├── login/login.vue   # 用户名 + 密码
│       ├── home/home.vue     # 概览卡片 / 光伏曲线 / 站点模式切换
│       ├── device/list.vue   # 设备列表（在线状态、类型徽标）
│       ├── device/detail.vue # 设备影子实时状态；PCS 显示模式切换
│       ├── revenue/report.vue# 日收益 / 月账单
│       ├── alert/list.vue    # 告警列表 + 确认
│       └── user/profile.vue  # 个人信息 / 通知开关 / 退出
```

## 运行

```bash
npm install
npm run dev:h5        # H5 开发，http://localhost:5173
npm run build:h5      # H5 构建
npm run type-check    # vue-tsc --noEmit
```

后端联调约定：

- H5 开发态由 `vite.config.ts` 把 `/api` 代理到 `http://localhost:8081`（后端常驻端口）。
- 小程序端没有代理能力，默认直连 `http://localhost:8081/api`；部署到真实域名时设 `VITE_API_BASE_URL`。
- 业务响应统一 `{ code, message, data }`，code 0/200 视为成功；HTTP 401 或信封 code 401 清 token 跳登录。
- token 经 `uni.setStorageSync('access_token', ...)` 持久化，请求自动带 `Authorization: Bearer <token>`。

## 页面与接口对照

| 页面 | 接口 | 说明 |
| --- | --- | --- |
| 首页 | `/api/revenue/overview`、`/api/revenue/power-curve`、`/api/devices`+`/api/devices/products`、`/api/sites` | 概览卡片逐项独立加载，单个失败不白屏；数据非今日时标注（非实时/历史） |
| 站点模式 | `GET /api/devices/{id}/strategy`、`PUT /api/devices/strategy` | 替代原"一键充放电"——后端无直接充放电指令，统一走站点策略版本（draft→canary 99→active），执行引擎默认演练模式不操作实体电池；下发需管理员角色，二次确认 |
| 设备 | `/api/devices`、`/api/devices/{id}`、`/api/devices/{id}/state` | 设备类型经 productId→产品模板 category 映射；影子属性名不固定，逐项罗列 |
| 收益 | `/api/revenue/daily`、`/api/billing/monthly` | 合计口径为列表合计（冲正与原行同日相抵） |
| 告警 | `/api/alert/records`、`POST /api/alert/records/{id}/ack` | 级别 urgent/important/info；确认即处理（后端无"已读"） |
| 我的 | `/api/auth/me`、`POST /api/auth/logout` | 通知开关仅本地存储，后端无推送通道 |

## 口径说明（如实）

- 天气卡片已移除：无数据源，展示假数据会误导。
- 远程"充电/放电/停机"按钮已移除：后端 `/api/devices/{id}/command` 虽存在但属管理员物理控制面，误触风险高；移动端控制统一收敛到策略模式切换。
- 首页"今日收益"等取最近有数据日，非今日时如实标注"（非实时）"。
