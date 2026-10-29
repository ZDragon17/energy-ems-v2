# 户用能源管理 APP（mobile）

基于 **uni-app + Vue3 + TypeScript + Vite + Pinia** 的户用光伏储能能源管理移动端工程。

## 技术栈

- uni-app（Vue3 `script setup` + TypeScript）
- UI：uni-ui 基础组件 + 原生 view/input/button
- 状态管理：Pinia
- 请求：uni.request 统一封装，baseURL 开发环境 `http://localhost:8080/api`
- 图表：首页近 7 天发电量用 div 柱状图；收益页用 conic-gradient 环形图，无第三方图表依赖

## 目录结构

```
mobile/
├── package.json
├── vite.config.ts
├── tsconfig.json
├── index.html
├── src/
│   ├── main.ts               # 入口（createSSRApp + Pinia）
│   ├── App.vue               # 根组件
│   ├── pages.json            # 路由 + tabBar
│   ├── manifest.json         # uni-app 配置
│   ├── api/
│   │   ├── request.ts         # uni.request 封装 / token 注入 / 401 跳转
│   │   ├── auth.ts           # 登录 / 资料 / 登出
│   │   ├── home.ts           # 首页概览 / 7 天发电 / 天气 / 远程指令
│   │   ├── device.ts         # 设备列表 / 实时数据 / 远程控制
│   │   ├── revenue.ts        # 收益报表（日/月）
│   │   └── alert.ts          # 告警列表 / 标记已读
│   ├── stores/
│   │   └── user.ts           # 用户态：token、登录、登出、手机号脱敏
│   ├── pages/
│   │   ├── login/login.vue
│   │   ├── home/home.vue
│   │   ├── device/list.vue
│   │   ├── device/detail.vue
│   │   ├── revenue/report.vue
│   │   ├── alert/list.vue
│   │   └── user/profile.vue
│   └── static/
│       └── logo.png          # 占位图，可替换
└── README.md
```

## 运行方式

### 方式一：HBuilderX（推荐）

1. 打开 HBuilderX → 文件 → 导入 → 从本地目录导入，选择本 `mobile/` 目录。
2. 菜单「运行」→ 运行到浏览器 → Chrome，即可在浏览器中调试 H5。
3. 运行到小程序模拟器需先在 manifest.json 中填入对应小程序 AppID。

### 方式二：命令行（Vite）

```bash
# 安装依赖（本仓库未提交 node_modules）
npm install

# 运行到 H5，浏览器访问 http://localhost:5173
npm run dev:h5

# 构建 H5
npm run build:h5

# 构建微信小程序
npm run build:mp-weixin
```

后端接口约定：
- 开发环境 H5 通过 `vite.config.ts` 中 `proxy` 把 `/api` 代理到 `http://localhost:8080`。
- 业务响应统一为 `{ code: 0, message: '', data: ... }`，`code === 0` 视为成功。
- 登录成功后 token 通过 `uni.setStorageSync('access_token', token)` 持久化，后续请求自动带 `Authorization: Bearer <token>`。

## 页面路由表

| 路径 | 页面 | 是否 tabBar | 说明 |
| --- | --- | --- | --- |
| `/src/pages/home/home` | 首页 | ✅ | 问候/天气、4 个数据卡、7 天发电柱状图、一键充放/停机 |
| `/src/pages/device/list` | 设备列表 | ✅ | 设备卡片（在线绿点/离线灰点），点击进详情 |
| `/src/pages/device/detail?id=xxx` | 设备详情 | ❌ | 实时 SOC/功率/温度/电压/电流 + 远程充/放/停 |
| `/src/pages/revenue/report` | 收益报表 | ✅ | 日/月切换、汇总、收益构成环形占比、明细列表 |
| `/src/pages/alert/list` | 告警列表 | ✅ | 三级颜色点（红/橙/蓝），点击展开详情、标记已读 |
| `/src/pages/user/profile` | 我的 | ✅ | 头像/昵称/脱敏手机号、通知开关、退出登录 |
| `/src/pages/login/login` | 登录 | ❌ | 手机号 + 密码登录，POST /api/auth/login |

## 规范

- 所有页面统一使用 `<script setup lang="ts">`。
- 所有金额展示统一 `toFixed(2)`，电量/功率保留 2 位小数。
- 后端联调前页面会因接口失败走 catch 分支，数据保持初始 0 状态，不会白屏。
