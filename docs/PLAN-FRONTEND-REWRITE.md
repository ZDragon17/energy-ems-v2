# 前端彻底重写蓝图（2026-11-01 定版 · 已完成）

> 用户决策：彻底重写 + 双主题可切换。技术栈不变（Vue3 + TS + Element Plus + ECharts + Pinia）。
> **状态：W0-W4 全部完成（2026-11-01），19 页重写完毕，全站走查通过，控制台无错误。**
> commit 链：b231d22(W0) → a65867a(W1+后端) → 6f01ee2(W2) → 22c2421(W3) → 1eef058(走查修复)。

## 一、诊断结论（重写依据，2026-11-01 实测）

A 类数据硬伤（重写中必须消灭）：

| # | 问题 | 根因 | 归属 |
|---|---|---|---|
| A1 | 首页/大屏 24h 功率曲线全程为 0 | 遥测种子停在 10-30 01:47，trailing 24h 窗口无数据，后端不回退水位 | 后端 |
| A2 | 告警中心标题/设备/时间三列全空 | 前端绑 `title/deviceName/createdAt`，后端返回 `message/occurTime/deviceId`；`ack` 状态错显"已恢复" | 前端 |
| A3 | 大屏站点收益排行 Y 轴 10^18 刻度 | 聚合/格式化口径错误 | 前端 |
| A4 | 饼图 0 值切片照常渲染、标签截断 "2.../3..." | 无零值过滤、label 越界 | 前端 |
| A5 | 乱敲 URL 白屏、logo 破图、admin/products 无菜单入口 | 无 404 兜底、logoUrl 指向不存在资源 | 前端 |
| A6 | 接口失败静默切 mock 假数据 | 每页 `catch { /* use mock */ }` | 前端 |

B 类骨架单薄：全前端 2800 行 / 19 页 ≈ 150 行每页；裸表格无筛选工具栏；无设计体系（全局 CSS 278B、公共组件仅 2 个）。

## 二、非目标（显式排除）

- **i18n 继续延期**：白标演示产品面向中文市场，重写页仍用中文硬编码（TECH-DEBT 既有条目顺延，不因重写翻倍工作量）
- 技术栈/构建链不动（vite/element-plus/echarts 版本照旧）
- 不动后端 API 契约（power-curve 水位回退是后端内部行为修复，不改签名）
- keep-alive 缓存策略、Sa-Token 鉴权链路、request.ts 信封拦截器保留（这层质量没问题）

## 三、设计系统（双主题）

### 主题机制

- Element Plus 官方 dark 方案：`html.dark` class + `element-plus/theme-chalk/dark/css-vars.css`
- 自定义 tokens 全部走 CSS 变量，`:root`（亮）与 `html.dark`（暗）两套取值
- `useTheme` composable：localStorage `ems_theme` 持久化 + 跟随系统初始值；header 放切换按钮
- 大屏 BigScreen 是独立暗色页面，不随主题切换

### Tokens（亮/暗两套）

| Token | 亮色 | 暗色 |
|---|---|---|
| `--brand-600`(主色) | `#2563eb` | `#3b82f6` |
| `--bg-page` | `#f5f7fa` | `#0b1220` |
| `--bg-card` | `#ffffff` | `#111a2c` |
| `--border-base` | `#e4e7ed` | `#1f2b40` |
| `--text-primary` | `#1f2d3d` | `#e5eaf3` |
| `--text-secondary` | `#6b7280` | `#9ca8bc` |
| 语义色 | success `#16a34a` / warning `#d97706` / danger `#dc2626`（暗色各提亮一档） | |

### 公共组件（新建 `src/components/`）

| 组件 | 职责 |
|---|---|
| `PageContainer` | 页面壳：标题 + 描述 + 内容区，统一 padding/背景 |
| `ProTable` | 列表骨架：search 插槽 + toolbar 插槽 + 表格 + 分页 + loading/empty/error 重试；`loader(params)→{records,total}`；`defineExpose.refresh()` |
| `StatCard` | KPI 卡：label + value + 单位 + icon + 趋势槽 |
| `ChartCard` | 图表卡：标题 + ChartEmpty 空态（数据全零/空时不画零线） |
| `StatusTag` | 状态/级别 tag 统一映射（告警级别、设备状态、任务状态） |
| `BrandLogo` | 内联 SVG 闪电标 + 系统名；white-label logoUrl 存在且加载成功才用 img（@error 回退 SVG） |

### 规约（全 19 页强制）

1. **零 mock**：删掉所有 `catch { /* use mock */ }`，失败走 `usePageData` 的 error 态 + 重试按钮
2. **零值图表不渲染**：pie 过滤 `value<=0` 且全零显示空态；曲线全零显示"暂无数据"
3. 数字格式化统一走 `utils/format.ts`（金额 `fmtMoney`、电量 `fmtKwh`、百分比 `fmtPct`，大数缩写 万/k/M）
4. 列表页一律 ProTable：筛选区（站点/关键字/状态）+ 工具栏（新建/导出）+ 操作列
5. 每页 `onUnmounted` 清理定时器；图表容器用固定 height 防止 resize 循环

## 四、工作包与验收

| 包 | 内容 | 验收 |
|---|---|---|
| W0 基建 | tokens/主题切换、BasicLayout 重写（菜单 IA 修复：储能策略归入工商储组、admin/products 入菜单）、router 404、6 个公共组件、usePageData/useTheme、format.ts、Login 页重写 | build 过；登录后亮暗切换生效；乱敲 URL 出 404 页 |
| W1 旗舰页 | 后端 powerCurve 水位回退修复；Dashboard、BigScreen、EnergyAnalysis、RevenueReport 重写 | 曲线非全零；排行轴正常量级；饼图无 0 值切片 |
| W2 列表页 | alert/center、admin/sites、admin/devices、admin/users、admin/operation-logs、admin/products、vpp/signing、vpp/dispatch、vpp/settlement 全部 ProTable 化；告警字段映射修正 | 告警三列有值且 ack≠已恢复 |
| W3 光储充+杂项 | evcs/* 4 页、strategy、wizard、Login 精修 | 每页 golden path 手工走通 |
| W4 收尾 | `npm run build` + vue-tsc 全绿；Playwright 逐页走查（截图 + console 无错误）；TECH-DEBT/PLAN 状态同步 | 全部通过才允许报告完成 |

## 五、执行纪律

- 每个工作包一个 commit（W1 含后端小修，commit message 声明）
- 重写是用户明确授权的全量替换：views 下页面用 Write 整文件替换，基建文件优先 Edit
- W0/W1 由主会话亲自实现立质量基线；W2 若逐页模板化后可并行派发，派发时以本文档 + 组件 props 为 brief
- 过程中 dev server 5173 热更新即所见即所得；最终验证必须真实浏览器走查
