# 14 前端横切核查（frontend/）

> 审计批次：全量代码走查第二阶段（横切一致性） · 日期：2026-11-06
> 范围：frontend/src/router/index.ts、api/request.ts、stores/**、composables/**、utils/**、locales/**、layouts/**、main.ts、vite.config、package.json、e2e/**（只读参考），并与后端 ModuleAccessRules / ModuleCatalog / SysMenuServiceImpl / V20+ 菜单种子交叉验证。

---

## 1. 核查范围与方法

- **实读代码**：router/index.ts（476 行全读）、api/request.ts + request.spec.ts、api/realtime.ts、stores/user.ts、stores/app.ts、composables/usePageData.ts + useTheme.ts、utils/format.ts / requestKey.ts / echarts.ts / chartTheme.ts、locales/index.ts + zh-CN + en、layouts/BasicLayout.vue（465 行全读）、views/login/Login.vue、App.vue、main.ts、vite.config.ts、package.json + package-lock.json、deploy/nginx.conf、docker-compose.yml。
- **后端交叉**：ModuleAccessRules.java（167 行全读）、ModuleCatalog.java（167 行全读）、SysMenuServiceImpl.visibleMenuPaths/visibleMenuTree（:170-300）、RealtimeController/RealtimePushService、db/migration V20/V39/V40/V41/V42/V48/V50 菜单种子与改路径迁移、application.yml jackson 配置。
- **模式扫描（grep 全 src）**：`v-html|innerHTML`、`setInterval|setTimeout|EventSource|requestAnimationFrame`、`clearInterval|removeEventListener|onUnmounted|onDeactivated`、`subscribeRealtime|usePolling`、`import.meta.env`、`toISOString|new Date(`、`console.log`、中文字符串行数。
- **依赖**：以 package-lock.json 锁定版本逐包核对（未联网跑 npm audit，见 §6）。
- 业务代码只读；本文件为唯一写入产物。未运行任何构建/测试/服务。

---

## 2. 逐项结论

### 2.1 路由守卫（canAccess / 菜单门 / 动态路由 / locked / 回跳）

**A. canAccess 与后端模型一致性 —— 总体对齐，1 处结构性失配（P1-1）**

- 模块码：前端全部 `meta.module` 取值（dashboard/bigscreen/admin/storage/energy/revenue/compute/alert/workorder/asset/reports/carbon/demand/oneline/evcs/vpp）与后端 `ModuleCatalog.MODULES` 16 个 code 一一对应，无漂移（ModuleCatalog.java:50-126 vs router/index.ts:7-303）。
- `superOnly` ↔ `@SaCheckRole("SUPER_ADMIN")`：4 个 superOnly 路由（/platform、/platform/tenants、/admin/menus、/admin/alert-templates、/admin/tariff-templates）均与后端平台专属接口对齐（router/index.ts:29-47,175-197；ModuleAccessRules.java:146-149 `any("/api/platform/**","admin")`、`any("/api/tenants/**","admin")`）。前端 superOnly 直接放行超管、跳过 menuPaths 裁剪（router/index.ts:381-384），与后端 `isPlatformSide` 对超管不剔除（SysMenuServiceImpl.java:227-229）一致。
- `roles:['admin']` ↔ isAdmin 布尔：store 的 `isAdmin = role==='admin'`，登录/会话恢复均以 roles 含 SUPER_ADMIN|admin 归一（stores/user.ts:71,148-150），与后端「角色码 admin/SUPER_ADMIN 即管理面」一致；切片 01 记录的「字符串 includes 永不匹配」旧缺陷确已修复（router/index.ts:378-380 注释+现逻辑）。
- `roles:['admin']` 门与后端写权限的对齐：1 处系统性遗漏（roles 字段缺位，见 P3-11）——后端写端点普遍 `@SaCheckRole({"SUPER_ADMIN","admin"}, OR)`（AlertRuleController.java:50 等），但前端 /alert/rules（router/index.ts:153-157）、/evcs/*（:247-268）、/vpp/*（:277-292）路由未标 roles，普通用户被角色菜单授权后可打开页面、保存/下发全部 403；后端菜单下发也仅对 /org/* 与 /compute/points 做了管理员过滤（SysMenuServiceImpl.java:231-234），未覆盖这些页面。
- menuPaths 子集门 ↔ 后端可见路径集：`canAccess` 的 `menuPaths.includes(routePath)`（router/index.ts:392）与后端 `visibleMenuPaths` = sys_menu C ∩ 租户有效模块 ∩ 角色菜单分配（SysMenuServiceImpl.java:170-249）语义一致；fail-open 口径（modules 快照空 / menuPaths 未 ready 放行）也与后端「无模块行=不裁剪」（SysMenuServiceImpl.java:184-186）对称。
- **[P1-1] `/bigscreen` 被 menuPaths 门禁判死：大屏积木对所有用户（含超管）不可达**。
  证据链：路由 `meta:{module:'bigscreen'}`（router/index.ts:20）→ `canAccess` 要求路径在 menuPaths 内（router/index.ts:392）→ menuPaths 来源是 sys_menu C 节点（SysMenuServiceImpl.java:216-249）→ 全部迁移无 `/bigscreen` C 节点（`grep -hoP "'C'..." db/migration/V*.sql` 路径清单无；V20__menu_seed.sql:23-45 及 V31/V39/V40/V41/V46/V48/V50 均未补）→ `ModuleCatalog` bigscreen 的 menuPaths 仅 `/admin/dashboard-designer`（ModuleCatalog.java:122-126）且该路径经 `isPlatformSide` 只下发超管（SysMenuServiceImpl.java:227-229）。唯一入口是侧栏底部按钮 `openBigscreen()`（BasicLayout.vue:321-328，`bigscreenVisible = !isSuperAdmin && modules.includes('bigscreen')`）→ 新标签打开 `/bigscreen` → 守卫命中 router/index.ts:392 拒绝 → toast「该页面未开通或已过期」并落 fallback。menuPathsReady（登录即拉取，stores/user.ts:85-95,175）恒为 true，故必现。仓库根 e2e-bigscreen.png 为历史产物，与当前代码矛盾不成立。
- 复现/验证：登录开通 bigscreen 的租户 → 点击「数据大屏」按钮 → 弹窗提示并回到首页。

**B. fallbackRoute 死循环 —— 主路径安全，1 处防御缺口（P3-1）**

- fallbackRoute 取第一个 `meta.module && canAccess` 的路由（router/index.ts:402-411），canAccess 过滤保证回跳目标能过守卫，不会无限反弹；无 dashboard 模块的租户不固定回 Dashboard（:398-400 注释，Login.vue 落地分流亦走 fallbackRoute，views/login/Login.vue script 内 `router.push(fallbackRoute(...) ?? '/dashboard')`）。
- **[P3-1]** fallbackRoute 不排除 locked 路径：locked 拦截只发生在 beforeEach 对 `to` 的检查（router/index.ts:444-450），不在 fallback 过滤条件里。若首个可访问候选恰是授权过期（locked）模块页，将「锁定分支 → fallback → 同一候选 → 锁定分支」循环，且该分支用未节流的 `ElMessage.warning`（router/index.ts:445）。当前 FREE 模块授权永久（切片 01 §3.1：FREE upsertGrantRaw 永久），dashboard 等免费页不可能 locked，实际不可达；属防御性缺陷，建议 fallback 过滤时排除 `collectLockedPaths`。

**C. 动态菜单路由 —— 语义安全已做，但功能本体带 3 个潜伏缺陷（P2-3）**

- 登出/换号 `resetDynamicRoutes()` 移除 `Dyn*` 路由并复位标志（router/index.ts:356-363；stores/user.ts:104-105 经动态 import 反向调用防静态环），跨会话继承问题已封堵。
- **[P2-3]** 三缺陷（当前 V20 种子 component 全空、无实际动态路由，全部潜伏；填值即触发）：
  1. 动态注册的 meta 只有 `{title}`（router/index.ts:336），无 module/roles/superOnly → canAccess 对该路由恒真（router/index.ts:375-395 各条件均不命中），越权防护完全依赖 menuTree 下发剪枝正确；若未来把 /admin/* 页面配成 component 下发，普通用户 URL 直达即过守卫。
  2. 直链/刷新首跳必 404：重放条件 `to.matched.length === 0`（router/index.ts:440）在注册 404 catch-all（router/index.ts:286-292 `/:pathMatch(.*)*`）后永远为假——未匹配路径命中的是 catch-all，matched.length≥1 → 注册完不重放 → 本次导航渲染 NotFound，需二次导航才生效。
  3. `resolveView` 失配仅 warn 跳过（router/index.ts:311-314,328-331），静默吞配置错误（可接受，但无上报）。

**D. locked 路径 / 404 / 刷新 / 直链回跳 —— 行为正确**

- locked：collectLockedPaths 与守卫拦截（router/index.ts:414-450），菜单禁用（BasicLayout.vue:30,44 `:disabled` + Lock 图标）+ 直访拦截提示，与后端 visibleMenuTree 过期标记（SysMenuServiceImpl.java:258-282）同一口径。
- 匿名直链任意路径 → 无 token 跳 Login 带 redirect（router/index.ts:430-432）；登录后非超管按 redirect 回跳、超管固定落 /platform（Login.vue script：redirect 优先 + menuPaths 含 /platform 判断）。redirect 未做 in-app 校验，但 vue-router push 不产生站外跳转（push('//x') 会被 pushState 同源策略拒绝），无开放重定向。
- 登录态刷新：token + userInfo + menuPaths(ready) + menuTree 四份 localStorage 快照恢复（stores/user.ts:44-73），快照残缺时 initSession 经 /auth/me 重建（router/index.ts:434-438；stores/user.ts:127-161），失败 logout 回登录页，不留 404 死页。已登录乱敲 URL → catch-all 404（canAccess 对无 module meta 的 NotFound 放行）。

### 2.2 请求层（api/request.ts）

- baseURL 硬编码 `'/api'` + timeout 15s（request.ts:46-49）；**无任何 import.meta.env 引用**（grep 全 src 0 命中），`.env.development` 的 `VITE_API_BASE=/api` 是死配置（frontend/.env.development:1）——无公开敏感 env 注入面，但也无环境级覆盖能力（P3-6）。
- 401（业务码与 HTTP 双分支）：清 token → `ElMessage.error` → `window.location.href='/login'`（request.ts:99-109,128-135）。**无并发刷新 token 机制**（无 refresh 端点，设计即「过期硬登出」，Sa-Token timeout 86400，application.yml）；无重试、无取消（AbortController 未接入，组件侧用序号守卫替代，components/ai/useSiteScopedLoad.ts:14-19 注释明确取舍）。
- **[P3-2]** 401 硬跳转丢失深链（不带 redirect query，request.ts:109）；并发多请求同时 401 时 `ElMessage.error` 未走 toastError 节流 → 连弹多条「登录已过期」（对比 2s 节流只用于业务错误，request.ts:17-25）。
- 错误提示去重：2s 窗口全局节流（request.ts:17-25），代价是窗口内不同文案被吞（可接受取舍，request.spec.ts:76-83 有回归）。
- blob 特例：JSON 错误信封解析避免把错误存成 .xlsx（request.ts:92-117），与切片 10 描述一致；blob 401 分支重复硬跳转逻辑（:105-109）。**[P3-3]** 导出接口共用 15s 超时（api/billing.ts:17、api/report.ts:50-53 走同一 instance），大报表导出会以「请求失败」告终，无独立长超时通道。
- 写去重：在途 + 完成 1s 窗口、GET 不去重、FormData 豁免、`__dedup` 静默拒绝闭环、`lastCompletedAt` >256 自清扫（request.ts:30-77），实现无泄漏（错误分支 releaseDedup:error.config 恒存在）。requestKey 稳定序列化（键排序递归，utils/requestKey.ts:12-26）正确，Map/Set 不支持但业务未用。
- SSE 特例：fetch 流式而非 EventSource（可带 Bearer，api/realtime.ts:9-12），指数退避 1s→30s、代际防双 loop、90s 假死看门狗、401 停止重连（api/realtime.ts:33-39,140-152,60-70），单例连接最后一个订阅者退订即关闭（:71-81）。实现质量好；但生产代理层会把它打断（P1-2）。
- XSS 面：**全 src 无 v-html/innerHTML/insertAdjacentHTML/document.write**（唯一命中是「纯文本渲染避免 v-html」注释，components/ai/AiInsightCard.vue:65）；ElMessage/ElNotification/ElMessageBox 均文本渲染；Login 背景图 URL 做了引号转义（Login.vue `bgStyle` computed）。残余面=token 存 localStorage（切片 01 P3 已录，request.ts:11 ems_token）。

### 2.3 stores

- 登录态：login 写 token/userInfo/modules/rawRoles 并落 localStorage（stores/user.ts:66-84）；initSession 合并语义（空字段回退旧值，:142-152）。
- 菜单缓存：menuPaths/menuTree 双快照 + ready 标志，失败保留旧值（:96-114）。
- 登出清理：**完整**——apiLogout → resetDynamicRoutes（防环动态 import）→ 清 token/USER/MENU_PATHS/MENU_TREE 四键（stores/user.ts:99-113）。SSE：订阅方在组件 onUnmounted/onBeforeUnmount 退订，最后一个退订关闭连接（api/realtime.ts:73-81）；登出跳 /login 使 BasicLayout 卸载 → keep-alive 缓存随之销毁（Vue KeepAlive 语义：宿主卸载时缓存实例一并卸载）→ 各页定时器/监听/echarts dispose 均触发。已逐页核实清理代码存在（BigScreen.vue:370-377、TrendChart.vue:35-41、RuleFlow.vue:456-459、RuntimeView.vue:193-196）。
- **[P3-4]** login() 不先清 menuState/menuTreeState：换账号登录时若 loadMyMenus/loadMyMenuTree 网络失败，沿用上一账号的 menuPaths（ready=true）裁剪新账号（stores/user.ts:66-84 未重置，:96-114 失败保留旧值）——方向 fail-closed（误拒不误放），但表现为新账号页面被误拦。
- **[P3-5]** appStore 白标状态登出不重置（stores/app.ts:19-41），换租户登录前短暂残留上一租户品牌；下一次 Login/BasicLayout mount 的 loadWhiteLabel 会覆盖（Login.vue onMounted）。另：白标后端公开读固定租户 1（WhiteLabelController.java:23-24,64-67），登录页品牌=租户 1，多租户白标仅在登录后生效。
- usePolling：3s 下限、visibilitychange 暂停、onActivated/onDeactivated/Unmounted 三层清理（composables/usePageData.ts:46-86），**无泄漏**；keep-alive 切走暂停的设计正确（ChargerMonitor.vue:117 注释自证）。

### 2.4 utils / composables

- 金额/数值：fmtMoney 千分位+2 位、≥1e4 万 / ≥1e8 亿缩写、fmtNum 自适应位数（utils/format.ts:5-19），展示层无精度问题；录入侧 el-input-number `:precision="4"` 电价、`:precision="2"` 需量（views/admin/TariffSchemes.vue:156,199,239），与后端 numeric 对齐。
- **[P2-4] 时区**：
  - `fmtTime` 用 `new Date(iso)` 解析后端无时区 LocalDateTime ISO 串（utils/format.ts:36-45，注释样例即 `2026-10-29T22:22:16.567398`），按**浏览器本地时区**解释；后端 jackson `time-zone: GMT+8`（application.yml:16-18，写库墙钟为 GMT+8）→ 非 GMT+8 浏览器全站历史时间偏移若干小时。
  - 三个报表页日期区间默认值 `new Date(...).toISOString().slice(0,10)`（views/carbon/Report.vue:119-121、views/demand/Analysis.vue:67-69、views/report/Custom.vue:119-121）：UTC 折算使 GMT+8 浏览器在本地 00:00–07:59 时 start/end 各偏一天，「end=明天」也折回今天；导出文件名同款（views/revenue/Report.vue:117，仅命名无害）。
  - 授权到期倒计时 `new Date(expiresAt)` 按浏览器本地解析（views/admin/Licenses.vue:150、views/platform/Overview.vue:152），跨时区 ±1 天误差。
- 无 toFixed 泛滥：format.ts 注释即「全站唯一事实源」，抽查未见页面绕过。
- 监听/定时器泄漏排查结论：**未发现未注销监听**——window 级 addEventListener 全部配对 removeEventListener（TrendChart.vue:31-41、BigScreen.vue:334,374、RuntimeView.vue:183,194、RuleFlow.vue:456-459 detach 全套 pointer/key 监听）；`theme-change` 自定义事件收发配对（useTheme.ts:31、TrendChart.vue:32,37）；requestAnimationFrame cancel 配对（RuleFlow.vue:440-451）。keep-alive 页面在 deactivated 期间的例外见 P2-2。

### 2.5 i18n

- 基座实现正确：fallback 链 zh→key、参数插值、持久化、Element Plus locale 经 ElConfigProvider 响应式联动（locales/index.ts:26-48、App.vue、main.ts:22 `$t` 注册）。
- **[P3-7] i18n 空转**：语言包仅 28 key（locales/zh-CN.ts:6-35，en 键完全镜像）；`setLocale` 无任何 UI 入口（grep 仅 spec 引用），`$t`/`t` 在页面组件零使用；非注释中文字符串约 **1944 行**（grep 中文字符并剔除 //、/*、<!-- 行口径，覆盖 views/components/layouts/composables/utils/stores/api/router）→ 切换语言后除 Element Plus 组件内置文案外整站仍为中文，「切换语言后残留」= 99% 界面。属 tech-debt 基座，非功能缺陷。

### 2.6 依赖漏洞与构建配置

- 锁定版本（package-lock.json）：axios 1.21.0、vite 5.4.21、element-plus 2.14.7、vue 3.5.44、vue-router 4.6.4、pinia 2.3.1、echarts 5.6.0、follow-redirects 1.16.2、form-data 4.0.6、cross-spawn 7.0.6、micromatch 4.0.8、nanoid 3.3.20、semver 7.8.5、rollup 4.66.0、esbuild 0.21.5、playwright 1.64.1（dev）。
- 运行时依赖未发现未修复的已知 CVE（axios≥1.12.2 已含 CVE-2025-27152/58754 修复；vite 5.4.21 ≥ 5.4.19 已含 dev-server 系列修复；form-data ≥ 4.0.4 已含 CVE-2025-7783 修复）。
- **[P3-8]** esbuild 0.21.5 < 0.25.0：GHSA-67mh-4wv8-2f99（esbuild serve 任意请求读文件）——仅 `vite dev` 开发面暴露，且 vite.config `server.host:'0.0.0.0'`（vite.config.ts:47）把 dev server 绑到全部网卡，开发机局域网可直连；生产（nginx 静态托管 dist，docker-compose.yml energy-web）不受影响。建议升级 esbuild ≥0.25 或 dev 收敛 host。dev 依赖 eslint 8.57.1 已 EOL（仅工具链，无运行时影响）。
- 构建配置：`build.sourcemap` 未开启（默认 false）→ 无源码泄漏；manualChunks 按需分桶（element-plus/echarts/vendor）且注释说明避免全量入口（vite.config.ts:16-33）；echarts 按需注册（utils/echarts.ts:2-22）；代理仅 dev（/api → localhost:8081，vite.config.ts:43-50）。**[P3-6]** Element Plus 图标全量注册（main.ts:17-19，约 300+ 组件进首屏 bundle）与 vite.config「按需引入」目标相悖。
- 生产 nginx（deploy/nginx.conf，docker-compose.yml energy-web 挂载）：SPA try_files ✓、Swagger 拦 404 ✓、安全头 ✓、client_max_body_size 2m ✓；**缺 SSE 直通（P1-2）**、无静态资产 Cache-Control/哈希失效策略（index.html 可被缓存导致旧版本引用已删除 chunk，P3-9）。

---

## 3. 问题清单

| # | 级别 | 问题 | 证据 |
|---|------|------|------|
| P1-1 | P1 | `/bigscreen` 大屏页对全部用户不可达：路由要求 menuPaths 包含该路径，但 sys_menu 从无 /bigscreen C 节点、ModuleCatalog.bigscreen.menuPaths 亦未登记，唯一入口按钮（开通 bigscreen 的租户可见）点击即被守卫弹回 | router/index.ts:20,392；SysMenuServiceImpl.java:216-249；ModuleCatalog.java:122-126；V20__menu_seed.sql:23-45；BasicLayout.vue:321-328 |
| P1-2 | P1 | 生产部署 SSE 全断：后端未设 `X-Accel-Buffering: no`，deploy/nginx.conf `/api/` 未关 `proxy_buffering`（默认 on），SSE 帧与 :ping 心跳被缓冲 → 前端 90s 看门狗反复断连重连；alert.fired 弹窗（告警实时提醒）、workorder.changed、telemetry.tick 即时刷新在生产全部失效，仅剩 60s 级轮询兜底 | RealtimeController.java:31-34；deploy/nginx.conf:26-33；api/realtime.ts:148-152；views/alert/Center.vue:136-147 |
| P2-1 | P2 | keep-alive 页 SSE 订阅/resize 监听在 deactivated 期间不暂停，与 usePolling 的「切走即暂停」设计自相矛盾：切走后 SSE 事件仍触发后台 API 重拉（AlertCenter 每条 alert.fired 重拉列表；RuntimeView 每个 telemetry.tick 拉 loadValues），仅终卸载才清理（当前无终泄漏） | views/alert/Center.vue:136-147（仅 onUnmounted）；views/oneline/RuntimeView.vue:188-196（仅 onBeforeUnmount）；views/evcs/ChargerMonitor.vue:120-123；views/workorder/List.vue:223-228；对照 composables/usePageData.ts:64-74 |
| P2-2 | P2 | 时区处理依赖浏览器：fmtTime 将无时区 LocalDateTime 按浏览器本地解析（后端墙钟 GMT+8），非 GMT+8 用户全站时间偏移；三个报表页日期区间默认值 toISOString().slice(0,10) 受 UTC 折算，GMT+8 凌晨打开时区间偏移一天 | utils/format.ts:36-45；application.yml:16-18；views/carbon/Report.vue:119-121；views/demand/Analysis.vue:67-69；views/report/Custom.vue:119-121；views/admin/Licenses.vue:150 |
| P2-3 | P2 | 动态菜单路由（潜伏，种子 component 全空）：①注册的 meta 仅 title，无 module/roles/superOnly，越权门对动态路由恒放行；②catch-all 404 使 `to.matched.length===0` 重放条件永假 → 直链首跳必 404；③失败仅 console.warn 静默 | router/index.ts:336,440,311-314,286-292 |
| P2-4 | P2 | 白标标签页标题残留：afterEach 硬编码「源枢能源管理平台」每次导航覆盖 loadWhiteLabel 设置的 document.title，白标租户切页即回默认品牌；index.html 标题同为硬编码 | router/index.ts:473；stores/app.ts:30；frontend/index.html:7 |
| P3-1 | P3 | fallbackRoute 不排除 locked 路径，极端配置下可产生「锁定→fallback→锁定」循环且提示未节流（FREE 模块永久授权使当前不可达，防御性缺陷） | router/index.ts:402-411,444-450 |
| P3-2 | P3 | 401 硬跳转丢失 redirect 深链；并发 401 未走 toastError 节流连弹多条 | request.ts:99-109,128-135,17-25 |
| P3-3 | P3 | blob 导出共用 15s 全局超时，大报表导出必超时失败，无长超时通道 | request.ts:46-49；api/billing.ts:17；api/report.ts:50-53 |
| P3-4 | P3 | login() 未先清旧账号菜单快照，getMyMenus 失败时新账号按旧账号 menuPaths 裁剪（fail-closed 误拦） | stores/user.ts:66-84,96-114 |
| P3-5 | P3 | appStore 白标状态登出不重置（换租户短暂残留旧品牌）；公开白标固定租户 1 | stores/app.ts:19-41；backend WhiteLabelController.java:23-24 |
| P3-6 | P3 | 构建项：Element Plus 图标全量注册（~300 组件进首包）与按需引入目标相悖；`.env.development` VITE_API_BASE 为死配置（request.ts 硬编码 '/api'） | main.ts:17-19；vite.config.ts:16-33；.env.development:1 |
| P3-7 | P3 | i18n 基座空转：28 key 语言包 vs 全站约 1944 行硬编码中文，无切换语言 UI，$t 零使用 | locales/zh-CN.ts:6-35；locales/index.ts:44-49；grep 口径见 §2.5 |
| P3-8 | P3 | esbuild 0.21.5 存在 dev-server 漏洞（GHSA-67mh-4wv8-2f99）+ vite dev 绑 0.0.0.0，开发机局域网暴露面；生产不受影响 | package-lock.json（esbuild 0.21.5）；vite.config.ts:47 |
| P3-9 | P3 | nginx 无静态资产缓存策略（index.html 无 no-cache），发版后旧 index.html 可引用已删除 chunk 白屏 | deploy/nginx.conf:8-17 |
| P3-10 | P3 | 孤儿路由：/system/white-label（V48 删菜单）、/system/roles、/system/user-sites（V50 删菜单）前端路由仍在但 menuPaths ready 后 URL 直达被守卫拒、无任何入口链接，对应组件成死代码；后端 V50 注释「URL 直达仍可用」仅对 API 成立，与前端守卫行为矛盾 | router/index.ts:187-212；db/migration V48/V50；WhiteLabel.vue |
| P3-11 | P3 | roles 门缺位：/alert/rules、/evcs/*、/vpp/* 等页面路由未标 roles（后端写端点要求 admin 角色），普通用户被角色菜单授权后页面可开、写操作全 403（页面可达但只读-报错的割裂体验） | router/index.ts:153-157,247-268,277-292；AlertRuleController.java:50,62,77,89；SysMenuServiceImpl.java:231-234 |

**统计：P0=0，P1=2，P2=4，P3=11。**

---

## 4. 与切片报告冲突处的裁定

1. **更正 slice 04（alert）**：slice 04:94,101,104 称 SSE 路径为 `/api/realtime` → 实际后端路由是 `/api/realtime/stream`（RealtimeController.java:30-31、前端 fetch 同路径 api/realtime.ts:117）。切片笔误，代码为准；slice 内其余 SSE 事件名（alert.fired/workorder.changed/telemetry.tick）核对无误。
2. **补充 slice 10（dashboard-report）**：slice 10:10 称大屏「白标标题」属实（BigScreen.vue onMounted 拉公开白标并写 appStore.systemName），但 slice 未发现主框架标签页标题被 afterEach 硬编码覆盖（本报告 P2-4）；slice 10 P2-8「SSE 驱动重查询风暴」成立，且与本报告 P1-2 叠加后，生产环境 telemetry.tick 大概率根本到不了前端（风暴被缓冲「缓解」的同时实时功能失效）。
3. **确认 slice 01（auth）**：§3.8 守卫流程六步描述与 router/index.ts 实读一致；P2-7（动态路由跨会话继承）修复属实（resetDynamicRoutes）；P3「token 存 localStorage」与本次结论一致，不重复计数。
4. **确认 slice 07（vpp-demand）**：其「前端仅靠 request.ts 1s 去重窗口防重」表述与 request.ts:30-49 实读一致（该判断为后端缺唯一约束的辅助论据，维持原级别）。
5. **确认 slice 02（site-device）**：SSE telemetry.tick 节流 1s（TelemetryBuffer:215-226）与前端消费端 BigScreen/ChargerMonitor 即时重拉对应无误。

---

## 5. 未核查项说明

- **mobile/**（uni-app）：超出本任务范围（slice 13-mobile-contract 已覆盖对齐性）。
- **npm audit 未联网执行**：基于 package-lock.json 锁定版本 + 已知 CVE 库比对，未做实时漏洞库查询；若需实时结果可在 CI 跑 `npm audit --package-lock-only`。
- **api/*.ts 逐端点字段级比对**：各切片（01/02/04/05/06/07/08/09/10/11）已完成路径/字段比对，本报告仅抽查了 role/auth/site/whiteLabel/billing/report/ai（AiBusinessError 改写 transformResponse，api/ai.ts:71-75）。
- **utils/thingModel.ts**：属切片 02 设备物模型域，未重复核查。
- **e2e/**：仅作行为参考读取（login/dashboard/platform/alert spec），未运行。
- **views 下各页面内部业务逻辑**：除守卫/轮询/SSE/时区相关样本外未逐一走查（属各切片职责）。
- **vue-router 对超长重定向链的运行时表现**（P3-1 场景）：未实际构造租户复现，仅代码推演。
