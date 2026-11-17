# 一座工商储站：从客户开通到首月运营交付

本走查以当前代码和 `SiteBusinessJourneyIT` 为依据，使用一个随机隔离客户、一座工商业站、同站的关口电表和 PCS。目的不是再列一遍模块，而是回答：谁接手、接手前有什么、做完交给谁、用什么证据证明完成。

**系统现状：平台开通、资产建档、遥测、告警、工单记录、计算和导出可以贯穿；投运签字、PCS 自动执行、故障验收、客户月度确认及收付款仍需系统外衔接。** 下文的业务角色不等同于系统角色。当前普通处理人不能写工单，管理员需要代录处理结果。

## 1. 先约定同一个案例与验收边界

客户有一座 100 kW 工商储站，配置一个进线电表和一台 PCS。案例月份为 2026-05：

- 电表 `importKwh` 是累计读数，从月初 00:00 到次月 00:00 含封口读数，每小时增加 10 kWh。
- 电价：谷 00–08 时 0.20 元/kWh，峰 08–12 时 1.00 元/kWh，平 12–24 时 0.50 元/kWh。HTTP 配置日末使用接口要求的 `23:59:59`。
- 每日 240 kWh；电度费 `80×0.20 + 40×1.00 + 120×0.50 = 116.00` 元；31 日 7,440 kWh、3,596.00 元。本例不配置正式月需量计费，不能外推到真实供电结算。
- PCS 的 `chargeKwh/dischargeKwh` 按当前计算器使用的逐拍增量构造；真实设备若上传累计量，必须先解决前七站已登记的协议口径冲突。

测试中只有一次性平台身份通过 SQL 引导；客户、初始管理员、授权、站点、设备、规则等通过真实 HTTP 创建。历史整月遥测是 SQL 合成输入；异常与恢复帧走设备 Key 的真实 HTTP 上报。显式 `flush()` 消除批处理调度时间的不确定性；补写历史月后调用 `refresh_telemetry_aggs()` 刷新嵌入式 PostgreSQL 的聚合视图，模拟后台刷新周期。它不是连续运行一个月的真实硬件验收，也不是浏览器逐屏操作验收。

## 2. 平台交给客户管理员：可登录且模块已开通

**系统外前置：** 商务约定客户主体、服务范围、模块、到期日、联系人；合同签署和付款没有在本系统形成交易流程。

平台 `SUPER_ADMIN` 在 `/platform/tenants` 创建客户，调用：

```http
POST /api/tenants
{"name":"客户名称","username":"唯一管理员名","password":"初始密码","modules":["storage","revenue","workorder","reports"],"expiry":"将来到期日"}
```

返回客户 ID。同一事务创建客户、租户管理员角色、初始管理员、免费模块与勾选的付费模块；不创建站点。`modules` 只传付费模块，免费模块自动开通。创建时直授与后续补授权路径不同：补开通付费模块须由平台生成激活码、客户激活，不能调用只允许免费模块的 `/api/licenses/grant`。

交给客户管理员的是登录名、初始密码、模块范围和到期日。客户登录后用 `/api/auth/me`、`/api/licenses/status/{tenantId}` 核对身份与授权。初始密码提醒可以关闭，当前后端没有强制首改门。建议交接时改密；`POST /api/auth/password` 会撤销旧会话，必须用新密码重新登录。

**完成证据：** 新客户能以自己的 token 访问授权模块。平台 token 创建的站点归平台自身租户，所以后续必须切换客户身份。

依据：[客户创建事务](../backend/src/main/java/com/energy/system/service/TenantService.java)、[开通请求](../backend/src/main/java/com/energy/system/dto/CreateTenantReq.java)、[登录与改密](../backend/src/main/java/com/energy/system/service/impl/AuthServiceImpl.java)。

## 3. 客户管理员交给实施人员：资产齐备且知道如何上报

客户在 `/asset/sites` 创建站点：

```http
POST /api/sites
{"name":"本站","type":"factory","capacityKw":100,"transformerKva":250,"storagePowerKw":100}
```

站点默认启用，**启用不是投运验收结果**。编辑时省略 `status` 会保留原状态，停用站须显式传 `status=1` 才启用。管理员看本租户全部站点，创建后会刷新管理员会话中的站点集合。普通人员要先在 `/org/users` 创建，再在 `/org/user-sites` 绑定站点；绑定会踢掉目标用户旧会话，需重登。

客户在 `/asset/devices` 或 `/asset/wizard` 选择平台已有产品模板，分别登记电表和 PCS，`POST /api/devices` 后状态为 `offline`。若没有产品模板，需要平台补共享目录。客户不能按向导提示自行进入平台产品管理完成创建。

管理员调用 `POST /api/device-auth/devices/{deviceId}/keys`，把一次性返回的密钥安全交给设备接入人员。每台设备使用自己的 Key；用户登录 token 不能上报遥测。向导此时的“接入成功”实际只表示建档成功，且签发 Key 失败不回滚成功页。

**完成证据：** SN、产品、站点归属正确，密钥已安全交接。施工、接线、表计安装位置、网关配置与网络连通仍由实施人员核验，数据库设备记录无法代替它们。

## 4. 实施人员交给运营：有数据、有计价、有异常检测

设备通过自身 Key 调用 `POST /api/devices/telemetry`。HTTP 成功表示进入缓冲；批量持久化后刷新心跳、设备 `online`，并评估告警。需回查设备状态、最新时间和实际值，而不能只看上报响应。

客户在 `/asset/tariff` 为本站创建生效日期不晚于计量日的方案，再分别配置峰平谷时段；在告警规则页配置本站 PCS `temperature > 80` 的规则。配置电价应核对供电约定，不能把演示默认价格当客户价格。

站点列表“就绪度”调用 `GET /api/dashboard/site-readiness?siteId=S`，可以辅助补配置，但它的 `ready=true` 只表示没有 `todo`：电表建档即算通过；TOU 有至少一段即通过；缺 PCS、缺遥测、缺告警规则及站外渠道只记 `warn`。**它不能作为投运签字。** 当前没有独立“确认投运”的接口或验收记录。

交给运营的材料应包含设备与网关清单、数据新鲜度证据、计量与电价口径、规则及通知联测结果。站外通知需要真实渠道与收件人约定；本走查不配置外部渠道、不发送真实通知。

## 5. 运营与处理人交接：策略记录、处置记录和恢复证据分别核验

### 正常运营

管理员在 `/strategy/energy-storage` 发布 `STANDARD_ARBITRAGE` 等模式。`PUT /api/devices/strategy` 激活的是平台站点级策略；`GET /api/devices/{id}/strategy` 用来回读配置。执行引擎默认关闭，开启后仍只写 `dryRun` 命令日志。**这一步尚未把本站策略交付给真实 PCS 自动执行。** 页面按 PCS 类别取首台的实现也要求操作者再次核对站点。

若现场另走手工指令，必须使用设备物模型定义的功能码，检查命令日志的发送结果、ACK 和目标遥测；策略 active 不能代替这些证据。本案例不向真实设备发送命令。

### 异常处置

同一 PCS 上报异常温度后，运营在 `/alert/center` 确认告警，再转工单：

1. `POST /api/alert/records/A/ack`：表示已看到，尚未恢复。
2. `POST /api/work-orders/from-alert/A`：创建关联同一告警、同一站点的工单。
3. `POST /api/work-orders/W/assign {"assigneeId":U}`：派给本站普通处理人。
4. 当前该处理人即使能查看工单，也不能调用流转写接口；需要管理员代录 `start` 和 `resolve`，解决时提交非空 `note`。
5. 此时工单可为 `resolved`，告警仍为 `ack`；再上报正常温度，独立核对新鲜遥测和告警 `recoverTime`。
6. 管理员 `close`，回看 `create/assign/start/resolve/close` 事件记录。

流转路径为 `POST /api/work-orders/W/transition {"action":"...","note":"..."}`。系统还允许未解决就直接关单；没有恢复证据门、验收人和重开路径。正常帧恢复、人工恢复、停报超时恢复均可得到 `recovered`，单看这个状态也无法证明设备修复。业务交接须保留本次正常帧时间和值，不应把工单状态自动当成验收。

## 6. 运营交给客户与财务：三份材料分别说明口径

| 材料 | 页面与接口 | 回答的问题 | 当前不能证明的事项 |
|---|---|---|---|
| 用电成本账单 | `/revenue/report` 的账单管理；`POST /api/billing/monthly/generate {siteId,yyyyMM}`；月单查询与 xlsx 导出 | 本站该月计费电量与费用是多少？ | 客户确认、发票、到账 |
| 储能日收益 | `POST /api/revenue/daily/calculate {siteId,date}`；`GET /api/revenue/daily` | 按当前遥测与费率公式，套利、需量节省等是多少？ | 策略执行因果收益、已收收入；需量日/月与PCS量纲仍需业务确认 |
| 运行指标报表 | `/reports`；模板预览及 xlsx 导出 | 指标逐日走势、有无缺测？ | 财务结算；缺小时返回 null，不应当零收益或零电量 |

月单只能生成已结束月份，缺日会补算；成功响应表示同步完成或幂等复用。已有月单不能通过版本加一静默替换。`generated` 仍只是已生成，底层虽有账期审核状态机，当前没有用户可调用的审核/确认入口。

收益页还有展示口径风险：`/api/billing/composition` 返回的套利与需量节省被页面标成电度电费/需量电费；顶栏文件名按单月收益命名，实际按年导出全部可见站点的月成本账单。交付时应使用账单管理按站点查询，并核对导出内容，不能从当前图名推断文件口径。

本案例应向客户交付可复算的 7,440 kWh / 3,596.00 元成本账单、独立收益明细及注明缺测的运行指标。测试每天构造谷充 10 kWh、峰放 8 kWh，按当前公式套利为 `8×1.00−10×0.20=6.00` 元/日，31 日合计 186.00 元；这只是模拟输入下的套利分项，不代表净利润。运行报表的 SOC 每小时为 50，31 个完整日的 AVG 均为 50；测试还解码两份 xlsx 核对内容。客户对账签字、差异处置、开票和收付款仍在系统外完成；不能在系统中宣称已闭环。

## 7. 证据入口与后续建设顺序

- 可执行证据：[SiteBusinessJourneyIT](../backend/src/test/java/com/energy/integration/SiteBusinessJourneyIT.java)，在同一租户、同一站点内贯穿接口，核对拒绝边界和金额。
- 设备接入与身份：[建档向导](../frontend/src/views/wizard/DeviceWizard.vue)、[上报服务](../backend/src/main/java/com/energy/device/service/TelemetryService.java)、[缓冲落库](../backend/src/main/java/com/energy/device/service/TelemetryBuffer.java)。
- 投运检查：[就绪度](../backend/src/main/java/com/energy/dashboard/service/SiteReadinessService.java)；工单交接：[接口权限](../backend/src/main/java/com/energy/workorder/WorkOrderController.java)、[工单状态与派单](../backend/src/main/java/com/energy/workorder/WorkOrderService.java)。
- 月度交付：[成本月单](../backend/src/main/java/com/energy/billing/service/BillMonthlyService.java)、[运行报表](../backend/src/main/java/com/energy/report/ReportService.java)、[收益页面](../frontend/src/views/revenue/Report.vue)。
- 完整缺口及定位：[TECH-DEBT 第9站](../TECH-DEBT.md)；回归日志位于 `backend/target/stop9-final-regression.log`，6 类 24 例通过，属于定向回归。

优先把投运验收证据与处理人权限/恢复验收串起来，再推进设备策略真实执行及回执；月度客户确认和支付应先确定业务规则与责任边界。它们需要明确业务决策，不应靠给当前成功状态改名字来冒充完成。
