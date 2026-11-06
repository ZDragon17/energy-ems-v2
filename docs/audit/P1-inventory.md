# 全量走查 · P1 盘点清单（2026-11-05）

> 本文件为走查总控骨架。各切片明细见 `docs/audit/slices/0X-*.md`，最终汇总报告见 `docs/audit/README.md`。
> 走查方法：P2 垂直切片（11 片，功能/逻辑/输入输出全量）→ P3 横切一致性（前后端契约、移动端契约、前端横切、安全）→ P4 资金与状态机复检（多轮）→ P5 汇总。

## 1. 技术栈基线
- 后端：Spring Boot 3.3.5 / Java 21 / MyBatis-Plus / PostgreSQL+TimescaleDB / Flyway（V1..V3x，34+ 迁移）/ Sa-Token+Redis / spring-integration-mqtt / spring-kafka / knife4j / easyexcel / resilience4j / micrometer
- 前端：Vue 3.5 + Element Plus 2.8 + Pinia + Vue Router 4 + axios + ECharts 5（Vite 5）
- 移动端：uni-app（H5 + 微信小程序），uni-ui

## 2. 规模
| 对象 | 数量 | 位置 |
|---|---|---|
| 后端 Java 文件 | 419 | backend/src/main/java |
| Controller | 41（含 197 个端点注解） | 见 §3 |
| 数据库表 | 55 | 迁移脚本提取 |
| 前端路由（静态） | 48（含动态菜单同步能力） | frontend/src/router/index.ts |
| 前端 API 客户端文件 | 37 | frontend/src/api/ |
| 移动端页面 | 7 | mobile/src/pages/ |

## 3. 后端模块（25 个包）
ai / alert / billing / carbon / common(config,context,exception,filter,mybatis,observability,realtime,spi,support) / compute / dashboard / demand / device(config,controller,decoder,dto,entity,lifecycle,mapper,service,thingmodel) / evcs / iot(auth,bus,config,mqtt,ota,protocol,shadow,simulator) / oneline / platform / report / revenue(calc,controller,dto,entity,mapper,service) / site / system(aop,config,controller,dto,entity,mapper,service) / tariff(engine,entity,…) / vpp / workorder(eventbus,mapper)

## 4. 关键异步通道
- Kafka topic：`energy.telemetry.raw`（遥测总线，energy.bus.enabled 开关）、`energy.alert`（告警事件总线）
- MQTT topic：上行 `energy/{sn}/telemetry`、下行 `energy/{sn}/command`；EMQX 外部鉴权钩子 `/api/device-auth/emqx/authn|authz`
- SSE：`/api/realtime/stream`（RealtimeController，TEXT_EVENT_STREAM）
- 定时任务（@Scheduled）：
  - BillScheduleService：CRON_DAILY（日账单）/ CRON_MONTHLY（月账单）/ CRON_DAILY_REVENUE（日收益）
  - StrategyEvaluationJob：`0 30 1 * * ?`；StrategyExecuteService：每 5 分钟
  - AlertTimeoutRecoveryJob：5min 轮询；OfflineScanService：5min 离线扫描；TelemetryAggRefreshService：5min 聚合刷新；TelemetryBuffer：500ms 刷盘；RealtimePushService 心跳

## 5. 路由/页面映射（前端静态路由摘要）
- 公开：/login；兜底 404
- 平台超管区（module=admin, superOnly）：platform 概览、platform/tenants、admin/menus、admin/alert-templates、admin/tariff-templates
- 租户 admin 区：asset/sites、asset/devices、asset/tariff、asset/wizard、admin/licenses、admin/users、admin/roles、admin/operation-logs、admin/products、system/white-label、system/roles、system/user-sites、oneline 设计器、大屏设计器、strategy/energy-storage
- 租户通用区：dashboard、energy/analysis、revenue/report、compute/points、alert/center、alert/rules、workorders、org/users、org/roles、org/user-sites、reports、carbon、demand、oneline-view、evcs/{dashboard,chargers,storage,revenue}、vpp/{signing,dispatch,settlement}、devices/:id、bigscreen（PREMIUM 积木门）
- 动态菜单：sys_menu C 节点 component 填值即注册；resetDynamicRoutes 防跨会话继承

## 6. 移动端页面
login / home / device(list,detail) / alert(list) / revenue(report) / user(profile)；api：alert,auth,device,home,request,revenue,strategy；store：user

## 7. DB 表清单（55）
alert_record, alert_rule, bill_daily, bill_item, bill_monthly, billing_job, billing_period, computed_point, dashboard_config, device_api_key, device_asset_record, device_command_log, device_instance, device_lifecycle_event, device_shadow, device_telemetry, dispatch_strategy, emission_factor, evcs_pricing, firmware, manual_meter, one_line_diagram, ota_task, ota_task_device, product_template, report_template, revenue_daily, site, strategy_evaluation, strategy_mode, sys_menu, sys_operation_log, sys_role, sys_role_menu, sys_tenant, sys_user, sys_user_role, sys_white_label, tariff_demand, tariff_scheme, tariff_step, tariff_tou_period, tariff_version_snapshot, tenant_module, thing_model_version, thing_register_map, user_site, vpp_dispatch, vpp_settlement, vpp_signing, work_order, work_order_event（另 Timescale 超表 V23）
