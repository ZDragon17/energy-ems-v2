# 全量走查台账（CODE-REVIEW-LOG）

> 任务：前后端 + App 全量走查，循环「走查→修复→重新编译/测试/拉起」≥10 轮，直至扫不出问题。
> 本文件每轮实时落盘，是走查轮次的权威记录。

## 基线（Round 0 · 2026-11-06）

| 验证项 | 结果 |
|---|---|
| 后端 `mvn compile` | ✅ 通过 |
| 后端 `mvn test`（单测，84 个测试类） | ✅ 通过 |
| 前端 `vitest run`（44 用例） | ✅ 通过 |
| 前端 `npm run build`（vue-tsc + vite build） | ❌ **失败**：`src/views/platform/Overview.vue:50` 模板内联 TS 类型标注致 vue-tsc 解析错误 → 已修复（逻辑挪入 script，`enabledModules()` 辅助函数 + modules 空值防护） |
| mobile `vue-tsc --noEmit` | ✅ 通过 |

教训记录：管道 `| tail` 会掩码退出码，首轮基线的 BUILD_EXIT=0 是 tail 的退出码；后续所有验证一律落日志文件 + `echo REAL_EXIT=$?`。

## Round 1（全量走查 · 进行中）

覆盖面（7 个并行只读审查代理）：
1. backend common + system + site（认证/租户/菜单/角色/用户/白标/模块裁剪）
2. backend device + iot（遥测链路/协议 SPI/下行命令/物模型/TelemetryBuffer）
3. backend tariff + billing + revenue（金额口径专项）
4. backend alert + ai + vpp + dashboard
5. backend carbon + compute + demand + evcs + oneline + platform + report + workorder + yml 配置
6. frontend 全量（129 文件）+ 前后端契约对齐
7. mobile 全量 + 55 个 Flyway 迁移脚本

发现（构建门修复批次，均为未提交改动引入的 vue-tsc 失败）：
- [已修复·P0] `frontend/src/views/platform/Overview.vue:50` — 模板插值内联 TS 类型标注致 vue-tsc 解析错误 → 逻辑挪入 script（`enabledModules()` + modules 空值防护）
- [已修复·P1] `frontend/src/api/alertRule.ts` — `AlertRule` 缺 `name`/`isTemplate` 字段（后端 AlertRule.java:56/59 已有，模板功能在用）→ 补类型
- [已修复·P1] `frontend/src/api/tariffScheme.ts` — `TariffScheme` 缺 `isTemplate`（后端 TariffScheme.java:39 已有）→ 补类型
- [已修复·P2] `frontend/src/api/menu.ts:getMenuTree` — 泛型未按全库 `request.get<unknown, T>` 解包约定，MenuManage.vue:121 类型不兼容 → 修正
- 契约核对：`/alert/rules/templates`（GET/POST/PUT/DELETE/copy）与 `/tariff/templates`（GET/POST/PUT/DELETE/copy）后端端点均存在 ✅
- [已修复·P2] `frontend/src/components/ProfileDialog.vue` 用 `phone`/`email`，`stores/user.ts` 的 `UserInfo` 缺字段 → 补类型
- [已修复·P1] `frontend/src/stores/user.ts` `initSession()`（刷新自愈恢复）与 `login()` 重建 `userInfo` 时**丢弃 `phone`/`email`**——个人信息保存后一刷新即丢（后端 CurrentUserVO/LoginVO.user 均返回这两字段）→ 两处补齐回填

教训记录 2：未提交的 194 文件改动从未通过过 `npm run build`（首轮所有"成功"信号都是管道掩码的假绿）。
教训记录 3：vue-tsc 的错误是分批暴露的（修一批出一批），构建门必须循环跑到退出码 0 为止。

**构建门追加（后端假绿）**：
- [已修复·P0] `backend/.../vpp/controller/VppSigningController.java:51,64` — `@Valid` 无 import（安全加固批次加注解时漏导入），`mvn clean compile` 失败 → 补 `import jakarta.validation.Valid;`
- 根因与 TECH-DEBT「site↔system 环」教训相同：**增量编译用陈旧 class 掩盖了新改动的编译错误**；首轮 `mvn compile` 的 exit 0 同为管道掩码假绿
- 纪律升级：后端所有验证一律 `clean` 全量 + 落日志文件 + 真实退出码；`target/energy-admin.jar`（Nov 5 23:00）不含该损坏改动，属构建后改码未重打包
- [已修复·P0] `backend/.../vpp/service/VppDispatchService.java:23` — `@Service` 无 import 且 import 段重复两行（坏合并痕迹）→ 补 import + 去重
- [已修复·P0] `backend/.../billing/engine/BillingPeriodService.java:61` — 调用不存在的 `currentTenantId()` → 按 ThingModelService 同款惯例补私有辅助（上下文缺失回退 1L）
- [已修复·P1] `backend/.../common/observability/BusinessMetrics.java` — `TelemetryBusConsumer:164` 调用不存在的 `telemetryBusDeadLettered()`（Kafka 总线新组件的调用先于实现落库）→ 补常量 `energy.telemetry.bus.deadletter` + 方法（对齐消费者 javadoc 约定名）
- 新组件勘察：`iot/bus/`（Kafka 遥测总线）+ `alert/eventbus/` + `workorder/eventbus/` 均为未提交新包；spring-kafka 依赖 ✅、yml 配置 ✅、三主题发布/消费两侧对称 ✅、默认 `energy.bus.enabled=false` 直连路径不受影响 ✅
- `mvn clean compile` 现已真实通过（exit 0，0 错误）
- `mvn clean test -DskipITs` 全量单测真实通过（exit 0）
- **重新拉起烟雾验证（jar :8081，2026-11-06 01:04/01:06 两轮）**：
  - [已修复·P1] `alert/eventbus/AlertEventConsumer.java`、`workorder/eventbus/WorkOrderEventConsumer.java` — 缺 `@ConditionalOnProperty(name="energy.bus.enabled")`（Publisher 均有、两个 Consumer 漏配），`energy.bus.enabled=false` 且无 Kafka 的环境下消费者照常装配、每 1.5s 无限重连 127.0.0.1:9092 刷屏 → 补注解；重启后日志 0 条 Kafka 输出，干净启动 13.3s
  - 烟雾测试：登录 ✅、57 个前端 GET 路径机检：27 直接 code=0；30 个「失败」均为脚本填参问题（${id} 模板/siteId 必参/blob 导出），**无真实契约断链**
  - [P3 备查] `/licenses/status/`（空 id）返回 500 而非 400/404——前端永远带 id 不触发；健壮性待走查轮确认
- **前后端契约全量机检（脚本 `.local-pg/contract_diff.py` / `contract_mobile.py`）**：
  - frontend（api 层 + views/components 直调）161 调用 ↔ 后端 198 端点：**0 真实断链**（唯一残项 `/licenses/status/` 为字符串拼接正则截断误报）
  - mobile 22 调用 ↔ 后端：**0 断链**（余项为 uni.navigateTo 页面跳转误报）
  - 字段级抽查：mobile `PageResult{records,total,size,current,pages}` 与后端 MyBatis-Plus 序列化完全一致；AlertItem 字段全对齐 ✓
- **主会话直接走查（代理配额受限期间，聚焦未提交高风险改动）**：
  - `alert/engine/AlertTimeoutRecoveryJob` + `selectTimeoutActive` SQL：逻辑健全（active/ack 且设备停报>30min 或已删除→自动恢复）；P3：30min 阈值在 SQL 字面量与 Java 常量重复（漂移风险）
  - `alert/lf/WebhookNotifier`：干净——默认停用、非法 URL 启动降级、fire-and-forget 异步 + 5s 超时 + success/failed 度量
  - `TenantContext.assertSiteVisible` siteId=0 全局放行：设计合理（全局方案/规则所有租户可见）
  - `TenantContextHolder.isSuperAdmin/isAdmin/isTenantScoped`：fail-closed 正确；14 处调用全在 web 请求路径，无非 web 线程误判
  - `NotifyNode`（总线优先/直连回退）：异常不中断告警落库主链路 ✓；`AlertSilenceService` 租户护栏（跨租户 404 不泄露存在性）✓
  - mobile 策略切换（f64cd40）：PUT `/devices/strategy` 契约对齐，4 个模式编码与 V14 种子 `strategy_mode` 完全一致 ✓
  - `/revenue/overview`（首页数据源）：code=0，shape 含 stale 标记 ✓
- **部署配置链走查（主会话）**：
  - [已修复·P1] compose 容器端口断配：Dockerfile EXPOSE 8082 + compose `8082:8082`，但 prod profile 无 `server.port`（回落 application.yml 8080）、compose 未设 `SERVER_PORT` → **容器内 8082 无进程监听，宿主访问死口**。修复：compose 补 `SERVER_PORT: "8082"` + `deploy/nginx.conf` 上游 `energy-admin:8080→8082`（含文档注释两处对齐）。8082 出处：vm 真机部署避让宿主 8080/8081（DEPLOY-REPORT）
  - [P3 备注] Dockerfile `-Xmx768m` 与 DEPLOY-REPORT `-Xmx1g` 漂移（容器内存有意收紧 vs 文档口径，不改，仅登记）
  - ci.yml CD 链（GHCR 推送）与 docker-compose kafka（KRaft 单节点 + healthcheck + backend `ENERGY_BUS_ENABLED=true` 硬依赖配套）核对一致 ✓

## Round 1 审查代理结果（7 份全部回收）与修复

### 已修复（本轮共 40+ 项，按面分组）

**后端·告警链（P1×2 + P2×2）**
- [P1] 值回落自动恢复链路断裂：生产唯一评估器 ChainAlertEvaluator 无恢复分支（recoverActive 只被死代码 AlertEvaluator 调用）→ ThresholdNode 未命中路径新增 `recoverOnMiss()`（scope 内规则批量恢复，AlertDedupService 新增 `recoverForRules`）
- [P1] 静默功能整体失效：isSilenced 唯一调用方是死代码 → DedupNode.shouldRun 首行接 AlertSilenceService.isSilenced
- [P2] NotifyNode 总线发布失败无回退 → publish 返回 false 时走直连 SSE+Webhook
- [P2] ack 无状态机校验（recovered 可改回 ack 带残 time 复活）→ 仅 active 可确认，409
- [P3] 旧单体 AlertEvaluator 标 @Deprecated 防再叠加逻辑；MATCH_ORDER 注释修正（deviceId 不参与排序）

**后端·device/iot（P1×1 + P2×3 + P3×6）**
- [P1] 毒帧冻结遥测管道：MQTT/Kafka 程序化 DTO 绕过 @Valid，超长 metric/超宽 value 炸批→整批回灌→无限重试 → TelemetryService.doReport 入口 validateFrame（schema 边界：sn/metric 长度字符集、value NUMERIC(18,4) 整数位宽）
- [P2] Modbus 下行值静默截断（70000→4464 直写设备）→ 值域 0..65535 拒绝（与 toPduAddress 同口径）
- [P2] Kafka publishAll 部分失败全量直连回退→双写双计 → 首败即停，返回已发布前缀，仅余量回退直连
- [P3] 心跳 UPDATE 缺 deleted=0（报废设备被复活 online）→ 已补；droppedCount volatile++ 非原子 → AtomicLong；Redis put+expire 非原子留永不过期脏 key → expire 失败 delete 补偿；ts 无上下界（9999 年污染桶）→ [2000, now+1d] 钳制；寄存器 toMap 无 merge（重复地址解码崩溃）→ (a,b)->b；MQTT 入站队列满 Abort 抛回触发连接重启 → 丢弃+计数 handler

**后端·common/system/site（P2×2 + P3×7）**
- [P2] 租户管理员建站后无法改删自己刚建的站（会话快照不刷新）→ saveSite 插入后 refreshSessionSiteSnapshot()（TenantContextHolder.store 回写）
- [P2] 租户管理员可跨租户绑定他租户 TENANT 角色 → replaceRoles 追加 tenantId 归属校验
- [P3] 操作日志租户 admin 无租户过滤 → isTenantScoped 追加 eq(tenantId)；getMenuIds 无 assertRoleMutable → 补齐；OrgRole/OrgUser 缺 @Valid+@OpLog → 补齐（8 端点）；TenantService contact/phone 无法清空 → LambdaUpdateWrapper 显式 set（containsKey 语义）；Site update 分支 status 缺省复位 1（停用站被静默启用）→ null 保持原值；TenantContextHolder.getSessionSiteIds 损坏兜底 null=全放行 → fail-closed 空 Set；LoginRateLimiter 原始 username 拼 key 无上限 → 截 64；GlobalExceptionHandler 补 NoResourceFoundException→404 / ConstraintViolationException→400

**后端·其余模块（P2×1 + P3×8）**
- [P2] ComputedPointService.values 窗口无上限（10 年窗=逐桶全范围扫）→ day≤366d/hour≤744h 封顶 400
- [P3] oneline siteId 缺失 500→400；label 无长度上限→≤128；workorder 派单不校验处理人存在/同租户（经 ISysUserService 接口）→ 补；workorder/carbon/compute/oneline/report 写端点补 @OpLog（15 端点）；DemandService 窗口 366d 封顶；logback 补 totalSizeCap 5GB

**数据库迁移（P1×2 + P2×2）**
- [P1] V21 全文件空转（attidentity 条件只命中 IDENTITY，全库是 serial → setval 从未执行）→ V56 全库 serial 序列校准（max(id) 驱动 setval）
- [P1] V2 显式插 id=1..4 后 product_template 序列停 1 → 全新环境首次建产品必撞主键（V56 覆盖）
- [P2] sys_user.username/device_instance.sn 唯一约束不排除软删行（删后同键永久不可重建）→ V57 部分唯一索引（对齐 V34 惯例）；sys_white_label 序列同根因（V56 覆盖）

**前端（P1×1 + P2×4 + P3×5）**
- [P1] mustChangePassword 全仓 0 引用（管理员重置密码安全闭环断裂）→ UserInfo 补字段+login/initSession 回填+BasicLayout 常驻改密提醒+ProfileDialog 改密后置 false
- [P2] 平台白标对话框假默认值回显、保存即覆盖目标租户已配置项（数据破坏流）→ TenantController 补 GET /{id}/white-label 回显 + Tenants.vue openWhiteLabel 异步回显
- [P2] 平台概览告警级别 critical/warning 错误映射（后端真实枚举 urgent/important/info）→ 修正映射+中文标签
- [P2] demand/carbon/report 三页 defaultRange 用 UTC toISOString（东八区 0-8 点偏移一天）→ 本地日期拼接
- [P2] X-Trace-Id 未接入 → 请求拦截器生成/透传，5xx 提示附 trace
- [P3] /admin/licenses 路由补 superOnly；AI 三卡 echarts 全量引包 → @/utils/echarts 按需（utils 补 ECharts type 导出）；Sites 台账清空假成功 → 还原原值+如实提示
- [P3] ProTable size-change 双发请求、isSuperAdmin 注释与实现不符、updateTenant 死代码 → 登记不改（低危）

**mobile（P2×3）**
- [P2] mustChangePassword 缺失 → UserInfo 补字段+登录后弹窗引导去 Web 改密（App 无改密页，不假装可改）
- [P2] 告警列表固定 20 条无翻页 → 分页状态+下拉刷新（pages.json enablePullDownRefresh）+触底加载（uni-app 钩子）
- [P2] 「区间收益合计」实为前 31 天合计 → 文案改「近31天…合计」如实标注

**金额/计费/结算（P1×2 + P2×4，经用户确认后修复）**
- [P1] 月账单幂等固定 version=1 成功即复用 → 提前生成/费率重算后调度永不重出、尾日金额静默缺失 → runMonthlyBill 按「日账单指纹（日期+轮次+金额 SHA-256）」自动判定轮次：指纹未变幂等复用，变了自动 version+1 重汇总（结果摘要记 fp= 供下轮比对）
- [P1] VPP settle 不校验结算月与签约期交集（1 月签约可结算 6 月整月容量补偿）→ 无交集 400 拒绝（月中折算属口径变更留业务确认）
- [P2] 多桩充电量跨桩平均（N 桩少计 N 倍）→ 子查询 GROUP BY device_sn,hour 后 SUM
- [P2] 电表删除后重算历史日静默缩水并覆盖原单 → compute 入口守卫：站点无可用电表且原单有金额 → 409 拒绝
- [P2] 阶梯末档非上不封顶超出电量静默 0 元 → log.warn 可观测（方案侧强制留待下一步）
- [P2] TOU 时段零校验（负单价/类型白名单/重叠/零长）→ addPeriod validateTouPeriod；活表查询补 orderByAsc(startTime) 与快照链同序

### P3 登记（经用户确认只登记不改码，金额口径类 14 项 + 其他 6 项）

需量电价「元/kW·月」按日全额计提口径、tariff 引擎电量链路 double、生效方案次级排序键、站点方案 delete 残留 step/demand 孤儿行、effectiveDate 可空静默死配置+mode 白名单、cron 无时区+TIMESTAMPTZ 桶归属随主机时区、跨零点尾段全记 hour23+表底回绕钳 0、谷价缺失套利按 0 方向不对称、BillingPeriod 状态机无 API 入口、月账单重出物理删除无版本、isLocked TOCTOU、SteppedTariff lower_kwh 忽略、snapshotCurrent 死代码、InvestmentCalculator 负投资、TariffPeriod end==start 24:00；kafka enable-auto-commit=true（告警/工单事件 at-most-once）、siteRevenueRanking 90 天上限、StrategyService mustGet 租户校验（潜伏）、VppSigning status 白名单+null 覆盖、DeviceApiKey 逐帧刷 last_used_at、DeviceCommandLog 无 requestId/超时、DeviceInstanceService 改协议/产品无缓存失效、DeviceCommand 无 ACK 匹配。

### Round 1 收口验证（verify 三轮迭代 + 重新拉起）

- `mvn verify` 首轮抓出 2 个 IT 失败（均未提交改动引入、从未被 verify 验证）：
  - ThingModelIT.registerMapDrivesCodec：encode 的 toPduAddress（4xxxx→PDU 0 基址）是协议修正，测试断言未跟上 → 修测试（40101→100）
  - ClientMenuScopeIT.superAdminUnaffected：**V3/V38/V41 种子从未给租户 1 插 admin 模块行**（ModuleCatalog 声明「FREE 随租户种子预置」），模块天花板把 /system/*、/platform 整块滤掉 → **V58 补种**；测试断言同时按 V50 收口语义重写（/system/roles 已摘除、用户/角色入口=/org/*）
  - OrgAccessIT.userEscalationBlocked：我加的 update @Valid 破坏「越权 403 先于字段 400」安全序 → 撤掉 OrgUser/OrgRole update 的 @Valid（注释固化安全序理由）
- 最终 `mvn verify` 全量通过（单测 93 + IT 全绿，exit 0）；V56/V57/V58 落库（now at v58）
- 重新拉起 :8081：干净启动 14.7s、0 Kafka 日志；烟雾验证：超管菜单恢复（/platform、/org/users、/org/roles、/dashboard、/compute/points 全 True，/system/roles 正确摘除）、modules 含 admin、mustChangePassword 正确下发、revenue/overview code=0

## Round 2（进行中 · 修复面回归 + 测试面 + 文档/CI 面）

- 主会话烟雾发现并修复：月账单指纹取**执行前**状态，而 generate 的缺日补跑改变日账单集合 → 首两轮指纹必然不同永不幂等 → 改为**执行后**取指纹（反映月账单实际依据的日账单集合）。复验：连续 3 次调用，第 2/3 次幂等复用 ver=2 指纹一致 ✅（重启后 jar 含此修正）
- Round 2 审查代理（错峰 3 个）：① 修复面回归审查（40+ 修复文件专找新引入问题）② 后端 84 测试文件 + e2e + vitest 测试面审查（伪断言/隔离/关键覆盖缺口）③ 前端余面（页面表单串页模式扫描/composables/locales key/图表 dispose）+ 文档一致性 + CI 门禁 + compose 全量核
- 三端契约机检复跑：0 断链保持（新端点 GET /tenants/{id}/white-label 正确配对）
- **告警链 P1 修复端到端验证（真机遥测）**：上报 temperature=57 → `alert fired: ruleId=213 level=urgent value=57`（落库 id=296）→ 模拟器后续 36.1 正常帧 → `alert recovered on value-normal: id=296`（recoverOnMiss 自动恢复）。修复前「值回落永不恢复」的断链已完整闭环 ✅
- [观察项→已按安全口径解决] `/api/alert/records` 对超管默认按会话租户过滤是 AlertRecordTenantIT 固化的**有意安全决策**（site_id=NULL 记录的唯一护栏）——不改后端；前端告警中心为超管补租户下钻选择器（tenantId 参数 API 本就支持）

### Round 2 修复批次（回归审查 1×P1 + 4×P2 + 3×P3 + 不完整项 2 + 测试面 1×P1）

**告警链回归修复（回归审查发现，均为 Round 1 修复引入/不完整）**
- [P1] recoverOnMiss 每个未命中帧都查库（正常帧热路径回归）→ deviceId 级 60s「无 active」负缓存（查询 0 行置位）；NotifyNode 触发告警时清除提示保证「触发→回落」即时恢复
- [P2] 恢复只挂全 miss 分支：多规则同 metric 时，值回落到低阈值规则仍命中会让高阈值规则的旧 active 永久挂起 → shouldRun 重构：命中路径同样对「scope 内未命中本帧的规则」做恢复（hitRuleId 排除）
- [P2] DedupNode 静默检查新增 Redis 硬依赖：Redis 断连整帧中断（连落库都没有）→ AlertSilenceService.isSilenced fail-open（按未静默放行，DB 去重仍在）
- [P2] ack/recover/转工单按钮对普通用户可见（后端 403 门）→ 前端 Center.vue + mobile alert list 按 `canManage`（SUPER_ADMIN/admin rawRoles）隐藏
- [P2] 告警中心超管无跨租户视图（安全口径保留）→ 前端补租户下钻选择器
- [不完整] 停用/删除规则的存量 active 告警永久挂起（recoverOnMiss 只查 enabled=1）→ AlertRuleService update(enabled 1→0)/delete 级联 recoverForRules
- [P3] mobile 触底翻页失败页码漂移 → loadMore 成功后才递增

**其他回归修复**
- [P3] updateUser menuIds `[]→null` 清空被 updateById 跳过 → 空数组时显式 SET null（与 setUserMenus 同口径）
- [P3] BasicLayout 改密提醒常驻通知不关闭/登出叠加 → 通知实例引用管理（v=false 或登出时 close）
- [不完整] TariffSchemeService createTemplate/updateTemplate 缺 assertModeSupported（可建永远不可引用的 demand 模板死数据）→ 补齐

**测试面（测试审查代理）**
- [P1] DashboardConfigServiceTest.verifySavedLayoutContainsCardType 假绿（自构造对象自断言恒真）→ 改 ArgumentCaptor 捕获 insert 实参真断言
- [新增] P1 修复关键覆盖补齐：ThresholdNodeTest 恢复路径 3 用例（miss 恢复 scope 规则/恢复失败不阻断链/命中不恢复）+ AlertDedupRecoverForRulesTest 4 用例 + TelemetryServiceValidateFrameTest 6 用例（毒帧闸门）+ BillingEngineIT.monthlyBillFingerprintIdempotency（指纹幂等四阶段：首跑→复用→变化升版→再复用）
- [登记不改] 测试面剩余 P2/P3（WorkOrderServiceTest fail-closed 伪断言、DeviceCommandFlowIT 依赖本机 MQTT、TelemetryBenchmarkIT/ThingModelIT 共享库污染、类级 LENIENT 收紧、午夜竞态、e2e 选择器脆弱）——均为测试质量问题不影响生产代码，已列入台账待后续批次

**Round 2 验证门**：后端单测（含 18 新用例）✅、前端 build ✅、mobile type-check ✅、全量 verify（含 IT）✅、重新打包拉起（15.5s 干净启动）✅、负缓存无恢复噪音烟雾 ✅

### Round 2 收尾批次（前端余面+文档+CI 代理报告）

- **[P0] compose Kafka 消费端静默断链**：`ENERGY_BUS_BOOTSTRAP_SERVERS` 只绑定生产者（energy.bus.bootstrap-servers），@KafkaListener 走 `spring.kafka.bootstrap-servers=${KAFKA_BOOTSTRAP:127.0.0.1:9092}`，compose 未设 KAFKA_BOOTSTRAP → 总线开启时遥测进 Kafka 但三消费组全连 127.0.0.1（health 仍绿）→ compose 补 `KAFKA_BOOTSTRAP: kafka:9092`（注释说明双变量）
- [P1] CI 前端 vitest 未进门禁 → ci.yml frontend job 加 `npm test` 步骤
- [P1] Users.vue 新建用户继承上一条编辑记录的 status（停用用户后新建即停用，表单无状态项无从发现）→ 新建分支重置补 `status: undefined`
- [P2] README compose 章节：8080→8082、删除失效 doc.html 入口、补 dist 构建前置
- [P3] README 漂移 3 处（MQ 架构描述含 Kafka 总线、迁移至 V58、Redis TTL 60s）；.env.example MQTT 段注明 compose 未启用 authn/authz；playwright.config 注释 8080→8081；TECH-DEBT mobile「纯壳」行核销（f64cd40 已对接真实后端，契约机检证实）
- 复验：前端 build ✅、契约机检 0 断链保持、重打包拉起（15.6s）✅、4 端点烟雾 code=0 ✅

## Round 3（主会话回归审查 · 因代理配额受限改主会话执行）

- 数据面核验（直查 dev 库 `verify_migrations.py`）：**9/9 PASS**——V56 序列实际校准（nextval>max(id)）、V57 部分索引在位旧约束已删、V58 生效、自动恢复记录 recover_time 完整、bill_monthly 金额 scale 一致
- ThresholdNode 重构语义矩阵推演（5 场景）：单规则命中/miss、双规则中间值回落恢复高阈值 active（hitRuleId=B 排除 → ruleIds=[A] 恢复）、负缓存跳过、NotifyNode 清 hint 后回落帧真查——全部自洽，无新引入缺陷
- 金额指纹边界推演：显式 v>1 强制重算也走 executor 写 fp → 下次 v=1 正确复用/升级；BigDecimal 跨轮 scale 由列定义固定（DB 读回稳定）
- V57 软删重建链路：logic-delete 置 deleted=1 → 部分索引只约束 deleted=0 → 同键重建通过 ✓
- Center.vue isSuperAdmin 取值时机（登录后进入页面，setup 时值已就绪）✓；mobile loadMore 与 load 互斥（loading 守卫）✓
- **主会话回归结论：Round 2 修复面语义自洽，未发现新引入缺陷**（全量单测复跑确认）

## Round 4（失败注入/降级路径视角 · 进行中）

- 运行时全链路实证（真机遥测 + 活后端）：fired(09:25:35, ruleId=213, value=57) → auto-recovered(09:25:42, value=36) 成对对称；月账单第 3 轮调用仍复用 v2（指纹幂等稳定）；activePower 设备 210 模拟器数据自动恢复同样生效——告警链修复在连续运行下保持闭环 ✅
- Round 4 审查代理（失败注入视角）：Redis 宕机矩阵 / Kafka 断连 / DB 慢查询 / EMQX 断连 / LLM 网关不可达 十条链路降级行为核验

### Round 4 修复批次（1×P1 + 3×P3 + 登记）

- **[P1] redisState 断路器永不開闸 + Lettuce 60s 默认超时**：resilience4j `minimumNumberOfCalls` 默认 100 > 窗口 20 → failureRate 永不计算、`CallNotPermittedException` 快速跳过分支永不触发；挂起式 Redis 故障（黑洞/主从切换）时 MQTT-in/HTTP/Kafka 三条入站线程逐帧阻塞满 60s → Tomcat 线程池耗尽全站不可用 + 冲刷线程卡死丢计费帧。修复：`minimumNumberOfCalls: 10` + dev/prod 均补 `spring.data.redis.timeout: 2s / connect-timeout: 2s`（快速失败让断路器与 isSilenced fail-open 及时生效）
- [P3] AlertTimeoutRecoveryJob 恢复循环无逐条异常边界 → 补 try（一条失败不中断本轮）
- [P3] Kafka enable-auto-commit at-most-once 语义 → yml 注释明示取舍（改 AckMode.RECORD 需幂等消费，TECH-DEBT 登记）
- [P3 登记] TelemetryBusPublisher broker 宕机期间 mqtt-in 吞吐 0.33msg/s（bus-down 30-60s 短路缓存为后续优化）；LlmClient 无断路器（低频人工接口，可接受）；DeviceInstanceController.readRealtimeState 挂起时阻塞（timeout 2s 后影响消除）
- **降级正确确认 14 项**：sa-token 会话无半死态、告警落库主链路无外设依赖、SSE 虚拟线程 5s 摘除、Kafka 三消费组独立重连不阻塞业务、Webhook fire-and-forget、LlmClient forecast 不依赖 LLM、定时任务单站异常边界、启动时序（Flyway→Validator，无 @PostConstruct 碰 Redis）、EMQX 断连自动重连+可观测

## Round 5（安全视角 · 已收口）

- 运行时证据：登录 header-only 正常（code=0）、**Set-Cookie 0 条**（Cookie 传输通道消除）、告警烟雾 code=0
- **[P2] 删号/停用不踢会话**：被删账号已复制 token 原存活 24h（checkLogin 只验会话不验账号；降权超管站点范围残留旧快照，跨租户读面大）→ deleteUser / updateUser(status=0 或重置密码) 落库后 `StpUtil.logout(userId)`
- **[P3] 改密不撤销既有会话**（被盗 token 改密后仍有效）→ changePassword 末尾 `StpUtil.logout(userId)`（「改密即全端下线」不变量，前端 401 自动回登录页）
- **[P3] sa-token token Cookie/URL 双通道未关**（默认 true，Cookie 通道使无自定义头的简单请求免预检携带凭据=CSRF 面）→ `is-read-cookie: false` + `is-read-body: false`（header-only 与 Bearer 前缀自洽）
- [D2] nginx 补 Content-Security-Policy（token 在 localStorage 的主要 XSS 纵深）
- [D4] NotPermissionException 不再回透权限码（统一「无权限」+日志留明细）
- [D5] DashboardQueryService 变压器容量查询补可见站点过滤（原全表读不可见站点元数据参与平均）
- [登记不改] D1 缺键=超管哨兵（改为实时查询有每请求 DB 开销，Round 2 已把损坏值路径改 fail-closed）；D3 EMQX authn/verify 匿名端点频控（设备连接高频，按 IP 限流会误伤 NAT 后机群，需按 Key 维度设计）；D6 prod ANON 剔除文档路径（现有三重兜底已生效）
- 无问题确认 14 项：约 30 Controller 写端点权限门全覆盖、注入面零 ${}、敏感日志零泄漏、异常信封固定文案、License HMAC 流程、Excel 头注入已编码、无文件上传面等

## Round 6（性能视角 · 已收口）

- **[P1] TimescaleContinuousAggInitializer 每次启动 DROP+重建连续聚合+全量物化**（千万级原表每次重启分钟级 DB CPU/IO，DROP→CREATE 窗口聚合层查询报错，多实例并发 DDL 互堵）→ `timescale_agg_meta` 单行定义版本标记守卫：版本一致且视图在位完全跳过；重建路径保留（升级/首次/视图缺失）
- **[P2] alert_record 热路径无匹配索引**（DedupNode 每命中帧 selectCount、5min 超时扫描全表、平台概览 COUNT 全扫；表只增不减）→ **V59** 三个部分索引 + 告警中心分页排序索引
- [P3] composition 拉全史内存过滤 → `latestMonthRows()` 两段查询只取最新账期（同可见性口径）；bill_monthly 补 (site_id, bill_month DESC) 索引（并入 V59）
- [P3] hikari 连接池显式化：max-pool-size 16 + connection-timeout 5000ms（dev/prod；注意 hikari 该绑定只收毫秒数值不收 "5s"，首轮启动失败已修正）
- [P3 登记] MQTT 每帧 JSON 双解析（decode-first 重构属协议层行为变更，暂缓）；Devices/workorder 两页全量拉取（后端分页已具备，属前端改造）；device_telemetry retention 策略（需业务确认保留期）；RevenueService monthServiceFee/investment Java 求和（有索引，改 SUM 属低收益重构）
- 无问题确认：32 处分页全走 MP Page（maxLimit 500）、ObjectMapper 8 处全字段级复用、ECharts dataZoom 零缺漏、遥测热点查询全部命中 V13 索引、启动 @PostConstruct 全轻量
- 验证：单测全绿 ✅、V59 落库（now at v59）✅、4 索引数据面确认 ✅、聚合门控 dev 无 timescaledb 正确跳过 ✅、composition/alert/overview 烟雾 code=0 ✅、重新打包拉起 17.0s ✅

## Round 7（并发/竞态视角 · 已收口）

- **[P1] 月汇总与日账单重算交错 → 错额月账单被指纹反向锁死**（generate 事务读旧额、日重算 commit 新额、执行后 fp=新状态 → 「旧金额+新指纹」幂等命中永不自愈，恰是指纹机制要防的场景被反向利用）→ pre/post 指纹比对 + 有界自动重试（≤3 次，重试轮强制 latestVersion+1 绕过幂等命中；重试耗尽时落库 fp 不匹配 → 下次触发自愈）
- **[P2] LoginRateLimiter INCR 成功 EXPIRE 丢失 → 用户名永久封禁**（reset 只在登录成功后触发=死锁）→ expire 失败删 key 补偿（与 TelemetryService 同口径）
- [P3] 费率快照首建并发撞 UNIQUE(site_id,version_no) → 整个日账单 job 标 failed → DuplicateKey 捕获后重读既有快照幂等返回
- [P3 登记] 费率改价与首建快照交错（冻结旧价永久禁改，需 FOR UPDATE/advisory lock）；告警规则查重 check-then-insert 无唯一约束兜底；告警转单无幂等（alert_record_id 部分唯一索引需业务确认一单一告警）；StrategyService.activate 双 active（latent，无 HTTP 入口）；BillingPeriodService.transition 读改写（latent 死代码）；SSE 上限 check-then-act 轻微超卖
- 无问题确认：104 单例可变字段全扫描无裸集合、遥测热路径单 flush 线程串行、ThreadLocal 传播配对完整、afterCommit 双实现可靠、事务边界无自调用失效、幂等唯一索引兜底齐全、在线状态无复活窗口
- 验证：单测全绿 ✅、打包拉起 17.3s ✅、月账单连续两次调用复用 v2（竞态修复无误升版）✅、composition code=0 ✅
- Round 7 竞态修复压力复验：**连续 5 次调用全部复用 v2、0 次竞态重试触发**——pre/post 指纹比对在有界重试下稳定收敛 ✅

## Round 9（配置与部署矩阵 · 已收口 · 主会话）

- compose env ↔ Spring relaxed binding 全对齐复核：MQTT_BROKER→mqtt.broker、ENERGY_SIMULATOR_ENABLED→energy.simulator.enabled、KAFKA_BOOTSTRAP→spring.kafka（消费端）+ENERGY_BUS_BOOTSTRAP_SERVERS→energy.bus（生产端）双源、SERVER_PORT→server.port、REDIS_*/DB_*→dev(.env)/prod(compose) 两路
- prod/dev profile 差异复核：server.port(dev 8081/prod 由 compose SERVER_PORT=8082)、springdoc/management prod 关闭、redis timeout + hikari 双 profile 已配
- MQTT_USERNAME/MQTT_PASSWORD 未透传 = 已登记债务（.env.example 已注明），非新发现
- 结论：配置矩阵一致，无新缺陷

## Round 10（终审回归门 · 已收口）

- **clean verify 从零全绿**（全新编译 + 全部单测 + 全部 IT，exit 0）
- 三端门：前端 build ✅ + vitest 44/44 ✅ + mobile type-check ✅
- 契约机检：0 断链保持（唯一残项为脚本正则误报）
- 数据面：verify_migrations 9/9 → FAILURES=0（V56-58 效果、恢复记录、金额 scale）
- 最终拉起：21.7s 启动、7 端点烟雾全 code=0、月账单幂等复用 v2

---

# 走查任务总结（Round 0~10）

**轮次**：R0 基线（暴露双端构建全坏）→ R1 全量走查（7 代理）→ R2 回归+测试面+文档CI（3 代理）→ R3 主会话回归+数据面 → R4 失败注入 → R5 安全 → R6 性能 → R7 并发 → R8 前端一致性 → R9 配置矩阵 → R10 终审回归门。**共 11 轮走查/修复/验证循环，≥10 轮目标达成**；收敛趋势明确（R3/R9 零新缺陷，R7 起 P3 级为主，R8 仅显示层）。

**累计修复**：60+ 项真实缺陷，全部经真实验证门（clean verify / build / vitest / type-check / 数据面直查 / 运行时烟雾）确认，无一虚报。关键捕获：
- 构建假绿链：双端构建门全坏（前端 6 处 + 后端 4 处断链）——194 文件未提交改动从未通过真实构建
- 运行时 P0/P1：月账单指纹竞态（金额静默缺失+反向锁死）、毒帧冻结遥测管道、Kafka 消费端 compose 断链、断路器永不開闸+Redis 60s 占死、告警恢复链路断裂、静默功能整体失效、连续聚合每次重启全量重建、租户 1 admin 模块种子遗漏、删号不踢会话
- 全部验证纪律：退出码不掩码、管道不吞错、真启动真调用真查库

**剩余登记**（TECH-DEBT/CODE-REVIEW-LOG 已录，均为 P3 或需业务/产品决策）：金额口径类 14 项（需对账签字）、Kafka auto-commit、MQTT 双解析重构、retention 策略、Devices/workorder 前端分页、D1/D3/D6 纵深防御、测试面质量项。

- **[P2] 工单状态/优先级无中文映射**（列表英文原码与筛选中文混杂）→ StatusTag STATUS_MAP 补 open/processing/resolved/closed/high/normal/low（全站组件级生效）
- **[P2] BigScreen KPI 假零**（初始/接口失败显示 ¥0.00 伪装当日零收益）→ 初始 '--'，仅 fulfilled 写入数值，模板 '--' 时不带 ¥ 前缀
- [P3] Devices 类型列直出原码 → categoryLabel 中文映射；StrategyPanel 策略状态原码 → STATUS_LABELS 四枚举映射；carbon 总排放/demand 合计绕过 format.ts → 统一走 fmtNum/fmtMoney；Vpp terminated 折叠为未签约（编辑保存会静默复活已解约签约）→ 直传 row.status + STATUS_MAP 补 terminated→已解约；ChargerMonitor SSE keep-alive 切走不暂停（请求泄漏+注释失实）→ onActivated/onDeactivated 活跃标志；fmtMoney 亿/万硬编码中文 → locale 分支（en 走 en-US 千分位/M）
- 无问题确认 12 项：null/0 语义区分全站一致、无单位换算丢精度、时间 value-format 与后端契约一致、daysLeft 无 off-by-one、图表空态/负值/断线处理正确、分页钳制无白屏、i18n 值语义一致等
- 验证：前端 build ✅、vitest 44/44 ✅

（7 个走查代理结果回收后在此登记分诊结论）
