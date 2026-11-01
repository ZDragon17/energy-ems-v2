# 断头链路收口计划（2026-11-01）

来源：5 路只读蜂群审计（后端常量 / 孤儿接口与死表 / 前端死绑定 / 主链路闭环 / 配置载体）。
目标：每条链路（主链/旁支/细节/边界）都有真实来源、真实落点；不留 mock、硬编码、只写不读、有接口无入口。

## 审计共识（跨路交叉印证）

1. **策略系统不闭环**：`dispatch_strategy` 只写不读（`findActive`/`canaryHit` 无调用方），四模式字典前后端各写死一份，无执行引擎，无"设备当前策略"查询接口；`strategy_evaluation` 生产永不写入。
2. **运行时没有真实数据源**：MQTT 默认关、无模拟器；`revenue_daily` 无定时写入；种子 7 天后全部过期。
3. **物模型指标名与消费方脱节**：Dashboard/Revenue 读 `pvPower/chargingPower/chargeKwh/dischargeKwh`，物模型声明的是另一套。
4. **AI 三件套是常量**：`siteId` 被忽略，前端无调用。
5. **金额相关硬编码**：VPP 单价 15/0.5（种子 12/2，自相矛盾）、充电 0.80/0.60、需量兜底 38、投资额 120 万、月=日均×30。
6. **多设备聚合错误**：小时曲线 `out[b]=v` 覆盖而非合计；计费多电表读数互相覆盖。
7. **管理入口缺失**：电价方案、告警规则、VPP 写操作、用户-站点绑定、角色、白标、产品 CRUD、设备详情/控制均有后端无页面。
8. **前端字段对不上**：操作日志、设备 SOC/功率、充电桩 SOC/fault、服务费、白标 copyright 等。

## 勘误

- "Modbus 解码未接寄存器映射"不成立：在用的 `ModbusRtuCodec` 已读 `RegisterMapCache`；旧 `ModbusProtocolDecoder` 仅测试引用（死代码）。
- 但 `ModbusRtuCodec` 本身有缺陷：按 2 寄存器步进却只读 1 个无符号 16 位，负值/大累计值无法表示（待修）。

## 波次

### Wave A：无卡点（不改金额口径、不 DDL）
- A1 前端对齐：OperationLogs 字段、Devices 列、ChargerMonitor、Report/EvcsRevenue 口径与导出、request.ts blob 错误、不存在图标、白标字段、`/auth/me`、删 `tariff.ts` 死代码、重复请求、大屏告警 total/过载显示、路由 roles、`user.id===1` 兜底、下拉截断。
- A2 后端正确性（非金额）：小时曲线多设备合计、`MAX(date)` 站点过滤、数据新鲜度/遥测中断不伪装、参数类型 400、排行去重、策略/任务租户取上下文、VPP 列表站点过滤与入参校验、MQTT 设备身份以 topic 为准、时间戳解析健壮、Modbus 编解码符号/32 位。
- A3 管理入口：告警规则页 + 种子规则、电价方案页（只接已有接口）、用户-站点绑定、角色管理、白标编辑、产品 CRUD、设备详情/状态/控制、VPP 新建/编辑。
- A4 策略真实化（依赖 B 的字典表批准）：模式字典读库、查询设备当前策略、执行引擎消费 active 策略。

### Wave B：卡点 2（DDL，需批准）
V14 迁移（全部新增、可空、小表，无数据重写）：
- `strategy_mode` 字典表（code/name/说明/参数 schema/启用/排序）+ 四模式种子
- `vpp_signing` 加 `capacity_price_per_kw`、`energy_price_per_kwh`
- `site` 加 `initial_investment`、`pv_capacity_kw`、`storage_power_kw`
- `evcs_pricing`（站点级充电电费/服务费）
回滚：反向迁移 drop 新增对象；因已上线数据仅为新增列，回滚不丢既有数据。

### Wave C：卡点 1（金额口径，改前出对账差异表，签字后才合并）
DispatchOptimizer 读真实电价；VPP 单价读合同；充电单价读 `evcs_pricing`；需量兜底 38 改缺失告警；投资额读 site；月折算按实际天数；计费小时增量口径与多电表分设备；充电量口径统一；收益构成口径与服务费；`revenue_daily` 定时写入；人工抄表接入计费；月账单补跑；无遥测不再静默零账单。

### Wave D：数据源与安全
模拟器（dev profile，使用物模型指标名）让运行时遥测自然产生；MQTT 校验 `device_api_key`；RLS 会话变量要么接上要么移除虚假安全感；物模型指标名对齐。

### Wave E：死代码处置
`DeviceShadowService`、`OtaService`/firmware 三表、旧 `ModbusProtocolDecoder`、`manual_meter` 无消费、mobile 空壳。

## 验证门
每波：后端真启动 + Playwright 走 golden path + 控制台无报错 + 异构复审（`group/review`）+ 分轮提交。
