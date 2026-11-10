# 能源管理系统（energy-ems-v2）全量代码走查报告

> 走查日期：2026-11-05 ~ 11-06。只读静态审计，不修改业务代码；未运行构建/测试/服务。
> 范围：后端（backend，419 个 Java 文件、41 Controller、198 端点、55 张表）、前端（frontend，129 个文件、48 条路由、37 个 API 客户端）、移动端（mobile，7 页面、18 个请求封装）、部署（deploy/、docker-compose、nginx、EMQX）、Flyway 迁移（V1..V53+）。

## 一、走查方法（多轮全量）

| 轮次 | 方式 | 覆盖 |
|---|---|---|
| 第 1 遍 盘点 | 端点/路由/表/通道全量清单 | 100% 结构面（见 `P1-inventory.md`） |
| 第 2 遍 垂直切片 | 11 个并行深度走查，功能→端点→逻辑→数据流→问题 5 段式 | 后端全部 25 个业务包 + 前端全部视图 + 移动端（`slices/01..11`） |
| 第 3 遍 横切一致性 | 前后端契约矩阵、移动端契约、前端横切、安全专项（`cross/12..15`） | 跨切片面 |
| 第 4 遍 高风险复检 | 资金链路独立复算（`cross/16`）、状态机复检（`cross/17`）、并发/事务/幂等（`cross/18`） | 对第 2 遍 P0/P1 逐条复核（共 31 条，全部成立，0 推翻）+ 补漏 |
| 第 5 遍 独立抽查 | 2026-11-06 按 `path:line` 独立复现 3 条 P0（不依赖前序报告结论） | 全部成立：Kafka 消费端未绑总线地址、日账单按月价×日需量累加、累计表码被 SUM/MAX |

每份明细报告含 `path:line` 级证据；本报告为汇总索引。

## 二、总体结论

- **架构与契约质量高**：198 个端点前后端双向比对 0 个失配；SQL 全参数化（无 `${}` 注入面）；金额全链 BigDecimal；错误信封/分页/枚举契约健康；登录强制拦截 fail-closed；无仓库内生产秘钥；前端零 `v-html`。
- **但存在 3 个 P0 / 50+ 个 P1 级问题**，集中在三条主线：①资金计算口径错误（真设备数据下会多收/少收客户钱）；②部署形态缺陷（Kafka/MQTT/SSE 配置使实时链路在生产不可用）；③角色注解系统性缺口（26 个付费模块写端点普通用户可写）。

## 三、P0（3 条，致命）

| # | 问题 | 证据 | 影响 |
|---|---|---|---|
| P0-1 | Kafka 消费端未绑定 `energy.bus.bootstrap-servers`，`TelemetryBusConsumer` 默认连 localhost:9092；compose 默认开总线 → 遥测只进 Kafka 不落库 | `iot/bus/TelemetryBusConfig.java:33`、`TelemetryBusConsumer.java:46-47`、`docker-compose.yml:94-96` | 总线开启时计费/看板输入全量静默丢失 |
| P0-2 | 需量电费「月价按日计」：每日 日MAX(activePower)×38元/kW·月，月账单逐日求和 → 放大约 30 倍（500kW 站 19,000→570,000 元/月，多收客户）；无配置站点 38 元兜底静默叠加 | `billing/service/BillDailyService.java:82`、`BillMonthlyService.java:79` | 资金级多收费 |
| P0-3 | 套利/充电收益对**累计表码**做 SUM/MAX：物模型定义 chargeKwh/dischargeKwh=「累计充电量/放电量」，装配器全天 SUM 采样值、看板用 MAX 当当日累计 → 真设备（生命周期表码）收益放大数量级 | `revenue/service/TelemetryRevenueInputAssembler.java:123-127`、`V14:69-70,82`、`dashboard/DashboardQueryService.java:184-206` | 演示模拟器曲线（每日清零）掩盖；真桩上线即爆 |

## 四、P1（汇总 47 条，按主题归并；逐条证据见切片/复检报告）

### A. 资金与计费口径（8 条）
1. TOU 电量 1h 迟归：[h−1,h) 消耗记入桶 h 电价，平→峰边界单站约 ±3,600 元/月（`TelemetryTariffComputeServiceImpl.java:222-234`）
2. 套利收益不按 TOU 切分：全天充电按谷价/放电按峰价，系统性多计且每日落库（`TelemetryRevenueInputAssembler.java:97-98`）
3. 充电桩 chargeKwh 日 MAX 口径在真表码下线性膨胀（`DashboardQueryService.java:189-206`）
4. 租户 admin 可改/删 site=0 全局默认费率，跨租户计费影响（`TenantContext.java:94`、`TariffSchemeService.java:236`）
5. TOU 单价可为负 → 负电费（`TouPeriodRequest.java:29`）
6. demand 模式方案计费必失败：选了出不了账单（`TariffQueryService.java:88` vs `TariffSchemes.vue:100`）
7. 月账单补跑绕过账期锁，覆盖 locked 日账单（`BillingJobService.java:246`）
8. 无方案站点静默按默认价（38 元/kW 需量兜底）计费，账单无标记（`TariffQueryService.java:139`）

### B. 权限/租户隔离（9 条）
1. 26 个付费模块写端点无 `@SaCheckRole`：Carbon 因子 ×3、DashboardConfig ×3、OneLine ×5、Report 模板 ×3、WorkOrder ×4、AlertRecord ack/recover ×2、ThingModel validate、ComputedPoint 等（`CarbonController.java:47-61` 等；对照约定 `ModuleAccessRules.java:113-114`）
2. 设备更新不校验新 siteId/不重算 tenantId → 租户设备可挂他租户站点（`DeviceInstanceService.java:139-152`）
3. 默认超管 `admin/admin123` 明文入库、无首登强制改密（`V2__seed_data.sql:4-8`）
4. EMQX 默认部署无鉴权（compose 未挂 hocon/未传凭据）→ 1883 匿名可伪造遥测（`docker-compose.yml:34-44`）
5. VPP 调度/结算读路径无 `assertSiteVisible`（`VppDispatchService.java:80-81`、`VppSettlementService.java:149-150`）
6. 手工抄表录入缺站点守卫（`ManualMeterService.java:30`）
7. 告警静默跨租户越权：siteId=null 放行，可压制他租户告警（`AlertSilenceService.java:58`）
8. 碳因子写无角色校验（并入 B1 计）
9. `@SaCheckPermission` 全仓零使用：菜单权限码已落库但按钮级权限实际不存在（`StpInterfaceImpl` 就绪未接）

### C. 功能完整性缺口（业务承诺 vs 实现，7 条）
1. EVCS 无充电站/桩/端口/会话/订单实体：充电全链（启动→计费→停止→结算、掉线补结算）缺失，仅剩定价 2 端点 + 遥测反推
2. 物模型声明 startCharge/stopCharge/gunStatus 后端零消费（`V2:63-77`）
3. 策略「下发」无真实设备动作：仅写命令日志且默认关闭，UI 却显示「设备侧生效中」（`StrategyExecuteService.java:33-40,211-246`）
4. OTA/设备影子目录为空、表已 DROP（V16），README 未如实标注
5. 告警值回落不自动恢复：恢复逻辑在死代码里，active 靠 5min 超时任务兜底（`AlertEvaluator.java:56-61` 死代码）
6. 告警静默功能完全未接线：责任链三节点均未调用 `AlertSilenceService.isSilenced`
7. 平台模板规则（is_template）参与真实匹配（`ThresholdNode.java:82-84`）

### D. 状态机/数据一致性（8 条）
1. 设备软删后同 SN 无法重建且返回 500（`V1:126` 唯一索引 + 逻辑删除过滤预查，`DeviceInstanceService.java:100-115`）；sys_user 同病（`SysUserServiceImpl.java:117-121`）
2. 报废/删除设备僵尸态：TelemetryBuffer 5min 正缓存无失效 + 心跳 UPDATE 无 deleted 过滤 → scrapped 被刷回 online（`TelemetryBuffer.java:186-193`）
3. 物模型双写源：发布只写版本快照不回写产品 JSON → 草稿回退（`ThingModelService.java:120`）
4. 设备时间戳格式不匹配静默回退服务器时间 → 污染计费小时桶（`TelemetryBuffer.java:236-247`）
5. 告警 ack/recover/自动恢复零事件传播：多端状态失同步（`AlertRecordService.java:69-90`）
6. 删除 meter 产品模板 → 其电表静默退出计费，账单少计为 0（`ProductTemplateService.java:96-98`）
7. VPP 结算月不校验签约期 + 无冲正端点，错单永久锁死（`VppSettlementService.java:58-67`）
8. 账期锁定状态机无入口，`isLocked` 恒 false；create tenantId 硬编码 1（`BillingPeriodService.java:44,58`）

### E. 并发/可靠性（8 条）
1. 月账单 31 天重算包进单事务，锁窗/连接占用放大（`BillMonthlyService.java:43-141`）
2. 调度池仅 4 线程：00:30/01:00/01:30 账单+评估与 500ms 遥测冲刷重叠 → 冲刷饿死、20k 队列溢出丢计费输入（`application.yml:12-15`、`TelemetryBuffer.java:125`）
3. billing_job 15min stale 接管与合法长任务并发双执行（`BillingJobService.java:133-166`）
4. 告警责任链在遥测冲刷线程同步 Kafka `.get(3s)`，阻塞即丢帧（`NotifyNode.java:65-71`）
5. 遥测消费异常全吞 + 位移自动提交 + 无 DLQ（`TelemetryBusConsumer.java:52-60`）
6. 总线部分发布失败整批回退直连 → 已入 Kafka 帧二次落库，差分计费重复（`TelemetryBusPublisher.java:47-61`）
7. 工单事件写事务内同步发 Kafka（未 afterCommit），broker 故障占满连接池（`WorkOrderService.java:216-224`）
8. TOU 时段重叠零校验 + 计价命中顺序不定（`TariffSchemeService.java:292`）

### F. 前端/部署可用性（7 条)
1. `/bigscreen` 大屏页对所有用户不可达：守卫要求菜单路径但 sys_menu 从无该节点（`router/index.ts:20,392`）
2. 生产 SSE 全断：nginx 未关 proxy_buffering + 后端无 `X-Accel--Buffering` 头（`deploy/nginx.conf:22-30`、`RealtimeController.java:31-34`）
3. 默认 profile=dev：裸 `java -jar` 即暴露 metrics/prometheus 且模拟器自动毒化计费（`application.yml:10`）
4. Modbus 0x06 帧寄存器地址错位（4xxxx 直接写 PDU），下行命令必然打错寄存器（`ModbusRtuCodec.java:146,153-154`）
5. 一次图运行态跨站点取值 + N+1 串行轮询（`RuntimeView.vue:123-138`）
6. 充电桩监控页 SSE tick 直接 reload() ≈1 QPS 打 DISTINCT ON 大表（`ChargerMonitor.vue:118-122`）
7. 负荷/光伏历史跨表计 AVG 而非求和 → 预测/准确率/放电封顶全链偏差（`AiForecastQueryService.java:99-118`）

## 五、P2/P3 规模

- P2：约 110 条（各切片与复检报告逐条列出；重复主题：无分页全表查询、toISOString 时区错日、check-then-act 无唯一约束兜底、权限码死配置、双数据源口径混拼等）
- P3：约 130 条（文案/注释漂移、死代码、UX 细节）

## 六、对既有文档的更正

1. **TECH-DEBT「移动端部分 API 指向不存在接口（纯壳）」不成立**：18/18 请求全部命中真实端点，移动端是 Web 调用面的严格子集（`cross/13`）。
2. **TECH-DEBT「62 写端点、9 无注解」过时**：实测 112 写端点、33 无角色注解（7 个刻意例外、26 个缺口）（`cross/15` S-01）。
3. 切片少量细节更正：SSE 路径实为 `/api/realtime/stream`；切片 06 P3-6 举证字段有误；协议缓存/诊断缓存「无界增长」降级 P3；双实例 Webhook 重复改为配置相关（`cross/17`、`cross/18`）。
4. ROADMAP「移动端 13 端点」实为 17。

## 七、亮点（走查确认，非客套）

- 计费骨架：费率快照锁定+改价 409 封锁、billing_job 唯一键+乐观锁幂等、日账单冲正链+部分唯一索引、账单连续性硬校验
- 安全基本面：全量登录强制、模块门 fail-closed + 启动期覆盖校验、BCrypt+恒时比较、审计脱敏异步化、全参数化 SQL、无 SSRF/路径穿越面、导出无越权
- 前端：canAccess 与后端三层门禁一致、登出清理完整、错误信封处理规范
- 契约：198 端点 0 失配，金额 BigDecimal 全对齐

## 八、修复优先级建议

1. **上生产前必须修（P0 + B 组 + E1/E5/E6）**：Kafka bootstrap、需量计费口径、累计表码口径、26 个写端点角色注解、设备更新租户守卫、EMQX 部署鉴权、默认口令轮换+强制改密、调度池隔离、消费端 DLQ
2. **业务对账卡点（人工确认金额口径）**：需量电价周期定义、无方案站点默认计费是否允许、套利收益 TOU 切分口径、月账单冲正机制
3. **功能缺口决策**：EVCS 会话/订单、OTA/影子、策略真实下发——要么补实现，要么从 UI/文档中删承诺（当前是「界面承诺、后端没有」的最危险状态）
4. 多实例化前置：MQTT $share 共享订阅、@Scheduled leader 锁、Kafka 消费组隔离

## 九、报告索引

- 盘点：`docs/audit/P1-inventory.md`；端点清单 `backend-endpoints.tsv`
- 切片：`docs/audit/slices/01-auth-system.md` … `11-workorder-oneline.md`
- 横切：`docs/audit/cross/12-api-contract.md`、`13-mobile-contract.md`、`14-frontend-crosscut.md`、`15-security.md`
- 复检：`16-money-second-pass.md`、`17-state-machine-second-pass.md`、`18-concurrency-third-pass.md`
