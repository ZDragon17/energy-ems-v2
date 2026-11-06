# 切片 02 走查报告：站点 / 设备 / 资产 / 物模型 / 虚拟点

> 范围：`backend/src/main/java/com/energy/site/**`、`com/energy/device/**`（含 lifecycle、thingmodel、decoder、config）、
> `com/energy/compute/**`（虚拟点位，V24/V25/V29 落地处）、
> `frontend/src/views/device/**`、`views/wizard/**`、`views/admin/Sites.vue`、`views/admin/Devices.vue`（顺带核对 `views/admin/Products.vue`、`views/compute/Points.vue`、`components/device/*` 以验证契约），
> Flyway V10/V12/V23/V24/V25/V29（并核对 V1/V5/V8/V13/V15/V34/V41）。
>
> 方法：只读通读；所有结论均来自实际读到的代码/迁移，行号可回溯。未运行构建/测试。

---

## 1. 功能清单（用户视角）

| # | 功能 | 用户可感知行为 |
|---|---|---|
| 1 | 站点列表 | 按当前用户可见站点分页展示，支持名称模糊 + 类型过滤 |
| 2 | 新建/编辑站点 | 名称、类型(factory/evcs/home)、地址、装机容量、变压器容量、初始投资额、光伏容量、储能功率 |
| 3 | 停用/启用站点 | `status` 1/0，仅列表标签展示，无业务侧联锁 |
| 4 | 删除站点 | 逻辑删除（`site.deleted=1`），**不校验**是否存在设备/绑定残留 |
| 5 | 站点收益台账完备性 | 列表用「已配置/未配齐」标出三字段缺失，供收益测算页判断 |
| 6 | 站点充电定价（内联） | 每行独立拉一次 `/api/evcs/pricing`，展示电费/服务费/生效日；失败可点击重试 |
| 7 | 用户-站点绑定 | 管理员把站点分配给用户；全量覆盖式保存，无单条解绑 |
| 8 | 查看绑定 | 本人可查自己的；他人需 admin/SUPER_ADMIN |
| 9 | 设备列表 | 按站点/产品/在线状态过滤；前端关键字与分页均为客户端处理 |
| 10 | 设备 CRUD | siteId/productId/sn/name 必填；SN 唯一校验；新建后状态固定 `offline` |
| 11 | 设备实时状态 | 读 Redis hash `device:state:{sn}`，仅 soc/activePower/temperature 三类指标会被写入 |
| 12 | 远程指令下发 | 仅在线设备；协议编码（MQTT JSON / Modbus CRC）→ 写 `device_command_log`(pending) → MQTT 发布；发布失败置 failed |
| 13 | 遥测上报 | 两条入口：MQTT 网关（已由 EMQX 认证）/ HTTP 直连（Bearer 设备 API-Key 且需与 SN 匹配） |
| 14 | 设备资产档案 | 采购/安装/维保/巡检/更换/报废 六类记录，时间线倒序 |
| 15 | 设备生命周期事件 | register/activate/bind/unbind/offline/scrap 六类；实际只产生 register 与 scrap |
| 16 | 设备报废 | 终态：status=scrapped → 吊销全部 active API-Key → 留档 + 留事件 → 逻辑删除 |
| 17 | 生命周期概览 | 档案数 + 事件数两个计数 |
| 18 | 产品模板（物模型载体） | 品类/名称/厂商/型号/物模型 JSON/状态，CRUD |
| 19 | 物模型发布 | 结构校验（properties/functions/events 最小契约）→ 兼容性检查（删除属性需 force）→ 版本快照 |
| 20 | 物模型版本历史 | 版本列表 + 只读快照 + 「载入为草稿」 |
| 21 | 寄存器映射 | 指标名 → Modbus 地址/类型/缩放，全量替换，地址重复拒绝 |
| 22 | 虚拟点位（虚拟电表） | 站点内 `code` 唯一，受限四则公式引用 `{metric}`，hour 逐桶 / day 完整自然日 SUM 折叠 |
| 23 | 虚拟点位曲线 | 缺数/除零桶返回 null（不补 0） |

---

## 2. 端点清单

> 全局约定：`SaTokenConfigure.java:55-57` 用 `SaInterceptor(handler -> StpUtil.checkLogin())` 对 `/api/**` 全量强制登录（白名单见 `:18-34`），所以**下文「权限注解=无」仅表示方法上无 @SaCheck\*，登录态仍由拦截器强制**。
> 模块级门禁见 `common/config/ModuleAccessRules.java`（`:92-100` 设备、`:163-164` 站点、`:116` 虚拟点位）。
> 统一返回 `Result<T>{code,message,data}`（`common/result/Result.java:19-26`），异常经 `GlobalExceptionHandler` 转 `code`。

### 2.1 SiteController `/api/sites`（`site/controller/SiteController.java`）

| # | 方法+路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| 1 | GET `/api/sites` | 无注解（登录强制）；模块：pub（`:164`） | `pageNum=1`、`pageSize=10`、`name?`、`type?`（`:53-56`，纯 `@RequestParam`，无校验） | `Page<SiteVO>`（含 records/total/current/size） | `SiteServiceImpl.pageVisibleSites`:96 → `getVisibleSiteIds`:58 → `SysUserMapper.selectById` / `SysRoleMapper.selectRoleCodesByUserId` / `siteMapper.selectList` + `page()` |
| 2 | POST `/api/sites` | `@SaCheckRole({"SUPER_ADMIN","admin"}, OR)` `:68` + `@OpLog` `:67` | `@Valid SiteSaveReq`（name/type `@NotBlank`；initialInvestment/pvCapacityKw/storagePowerKw `@DecimalMin(0)`；其余无校验） | `Result<Void>` | `saveSite`:120 → insert 分支 `:133-137` |
| 3 | PUT `/api/sites/{id}` | 同上 `:83` | 同上 + `id`（`req.setId(id)` `:86`，以路径为准） | `Result<Void>` | `saveSite` 更新分支 `:138-146`（`assertSiteVisible` + 存在性检查 + `updateById`） |
| 4 | DELETE `/api/sites/{id}` | 同上 `:98` | `id` | `Result<Void>` | `deleteSite`:153 → `assertSiteVisible` → `deleteById`（逻辑删） |

### 2.2 UserSiteController（`site/controller/UserSiteController.java`，无类级 `@RequestMapping`）

| # | 方法+路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| 5 | POST `/api/users/{userId}/sites` | `@SaCheckRole({"SUPER_ADMIN","admin"},OR)` `:45` + `@OpLog` `:44`；模块 anyOf(admin,asset) `ModuleAccessRules:155` | `@Valid UserSiteBindReq{ @NotNull List<Long> siteIds }` | `Result<Void>` | `UserSiteServiceImpl.bind`:43（`@Transactional`）→ `ensureScoped`:77（用户+逐站点租户校验）→ delete 全量 → 逐条 insert |
| 6 | GET `/api/users/{userId}/sites` | 无注解；方法内 `StpUtil.getLoginIdAsLong() != userId` 时 `checkRoleOr("admin","SUPER_ADMIN")` `:62-64` | `userId` | `List<Long>` | `getSiteIds`:64 → `ensureScopedUser`:97 → `selectList(user_site)` |

### 2.3 DeviceInstanceController `/api/devices`（`device/controller/DeviceInstanceController.java`）

| # | 方法+路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| 7 | GET `/api/devices` | 无注解；模块 pub `ModuleAccessRules:100` | `siteId?`、`productId?`、`status?` | `List<DeviceInstance>`（裸数组，**无分页**） | `DeviceInstanceService.list`:40 → `assertSiteVisible(siteId)` → 租户过滤 `:44-46` → 可见站点 IN `:51-54` → `selectList`:63 |
| 8 | GET `/api/devices/{id}` | 无注解 | `id` | `DeviceInstance`（含 tenantId/deleted） | `getById`:72 → `selectById` → 404 或 `assertSiteVisible(entity.siteId)` |
| 9 | POST `/api/devices` | `@SaCheckRole` `:55`；模块 write(admin,asset) | `@Valid DeviceInstanceRequest{@NotNull siteId, @NotNull productId, @NotBlank sn, @NotBlank name, protocol?}` | `DeviceInstance` | `create`:98 → `assertSiteVisible(siteId)` → SN 预查 `:100-104` → tenantId 兜底 1 `:111-112` → status=offline `:113` → insert → lifecycle register 事件（空 catch `:126-128`） |
| 10 | PUT `/api/devices/{id}` | `@SaCheckRole` `:62` | 同上 | `DeviceInstance` | `update`:139 → `getById`（旧站点守卫）→ SN 变更时唯一性预查 → `BeanUtils.copyProperties` → `updateById` |
| 11 | DELETE `/api/devices/{id}` | `@SaCheckRole` `:70` | `id` | `Result<Void>` | `delete`:159 → `getById` 守卫 → `deleteById`（逻辑删，**不吊销 Key**） |
| 12 | GET `/api/devices/{id}/state` | 无注解 | `id` | `Map<Object,Object>`（Redis hash 全量） | `readRealtimeState`:170 → `getById` → `opsForHash().entries("device:state:"+sn)` |
| 13 | POST `/api/devices/{id}/command` | `@SaCheckRole` `:84` | `@Valid CommandRequest{@NotBlank functionCode, params?}` | `Long`（命令日志 ID） | `DeviceCommandService.sendCommand`:63 → 在线校验 `:65-68` → `CommandEncoder.encode`:71 → insert log(pending) `:84` → `CommandTransmitter.sendEncoded`:89 → 失败 `markFailed`:107 |
| 14 | POST `/api/devices/telemetry` | **匿名**（`SaTokenConfigure:28` ANON + `ModuleAccessRules:95` pub） | Header `Authorization: Bearer <key>`（可选）+ `@Valid TelemetryReportRequest{@NotBlank/`@Size(64)` sn, @NotBlank/`@Size(64)`/`@Pattern([A-Za-z0-9_.]+)` metric, @NotNull BigDecimal value, ts?}` | `Result<Void>` | `TelemetryService.report(req, key)`:57 → `DeviceKeyVerifier.verifyForSn` → `doReport`:65 → `TelemetryBuffer.offer`:101 → 白名单指标写 Redis `:74-85` |

### 2.4 DeviceLifecycleController `/api/devices/{id}`（`device/controller/DeviceLifecycleController.java`）

| # | 方法+路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| 15 | GET `/asset-records` | 无注解 | `id` | `List<DeviceAssetRecord>` | `assetRecords`:139 → `getSiteId`(selectById) → `assertSiteVisible` → `selectList(device_asset_record)` |
| 16 | GET `/lifecycle-events` | 无注解 | `id` | `List<DeviceLifecycleEvent>` | `events`:147（同上） |
| 17 | POST `/asset-records` | `@SaCheckRole` `:66` | 内部类 `AssetRecordRequest{recordType, content, operator}`（无 `@Valid`，方法内手判空白 `:70-72`） | `DeviceAssetRecord` | `addAssetRecord`:97 → `mustGet` + `assertSiteVisible` → 类型白名单 `:100` → insert |
| 18 | POST `/scrap` | `@SaCheckRole` `:79` | `ScrapRequest{reason, operator}`（手判 reason 非空 `:82-84`） | `Result<Void>` | `scrap`:57（`@Transactional`）→ status=scrapped → 吊销 Key `:68` → addAssetRecord(scrap) → addEvent(scrap) → `deleteById` `:72` |
| 19 | GET `/lifecycle-summary` | 无注解 | `id` | `Map{assetRecords:long, events:long}` | `:92-94` 调两次全量查询后取 `size()` |

### 2.5 ProductTemplateController `/api/devices/products`（`device/controller/ProductTemplateController.java`）

| # | 方法+路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| 20 | GET `/api/devices/products` | 无注解；模块 read(admin,storage,evcs) `ModuleAccessRules:92` | 无 | `List<ProductTemplate>`（全租户，无分页） | `ProductTemplateService.list`:41 → `selectList` |
| 21 | GET `/api/devices/products/category/{category}` | 同 20 | `category` | `List<ProductTemplate>` | `listByCategory`:29 |
| 22 | GET `/api/devices/products/{id}` | 同 20 | `id` | `ProductTemplate` | `getById`:52（404 业务异常） |
| 23 | POST `/api/devices/products` | `@SaCheckRole(SUPER_ADMIN,admin)` `:49`；模块 write(admin) `:93` | `@Valid ProductTemplateRequest{@NotBlank category, @NotBlank name, manufacturer?, model?, thingModelJson?, status?}` | `ProductTemplate` | `create`:66 → `copyProperties` → status 默认 1 → insert（**不设 tenantId**） |
| 24 | PUT `/api/devices/products/{id}` | 同上 `:56` | 同上 | `ProductTemplate` | `update`:83 → `getById` → `copyProperties` → `updateById` |
| 25 | DELETE `/api/devices/products/{id}` | 同上 `:64` | `id` | `Result<Void>` | `delete`:96 → `deleteById`（**不校验设备引用**） |

### 2.6 ThingModelController `/api/devices/products/{productId}/thing-model`（`device/controller/ThingModelController.java`）

| # | 方法+路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| 26 | POST `/validate` | 无注解 | `PublishRequest{modelJson, force}`（路径变量 productId 未使用） | `Boolean(true)` | `ThingModelService.validate`:52 |
| 27 | POST `/publish` | `@SaCheckRole` `:52` | 同上 | `ThingModelVersion` | `publish`:98（`@Transactional`）→ validate → `latest` → `removedProperties` 兼容检查 → versionNo=prev+1 → insert 快照 |
| 28 | GET `/versions` | 无注解 | productId | `List<ThingModelVersion>` | `versions`:135 |
| 29 | GET `/latest` | 无注解 | productId | `ThingModelVersion` 或 `null` | `latest`:127（`ORDER BY version_no DESC LIMIT 1`） |
| 30 | POST `/register-map` | `@SaCheckRole` `:78` | `List<ThingRegisterMap>`（手判 null `:82-84`） | 保存后的 `List<ThingRegisterMap>` | `saveRegisterMap`:148（`@Transactional`）→ 逐条校验（metric/addr 1~65535/scale 0~6/type 默认 holding）→ 地址查重 → 先 delete 全量 → 逐条 insert |
| 31 | GET `/register-map` | 无注解 | productId | `List<ThingRegisterMap>` | `registerMapOf`:186 |

### 2.7 ComputedPointController `/api/computed-points`（`compute/ComputedPointController.java`）

| # | 方法+路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|---|
| 32 | GET `/api/computed-points` | 无注解；模块 compute `ModuleAccessRules:116` | `@RequestParam Long siteId` | `List<ComputedPoint>` | `ComputedPointService.listBySite`:49 → `assertSiteVisible` → `selectList(deleted=0)` |
| 33 | POST `/api/computed-points` | `@SaCheckRole` `:42` | `@RequestBody ComputedPoint`（**无 `@Valid`**，服务内手判） | `ComputedPoint` | `create`:59（`@Transactional`）→ `validate`:200 → `assertSiteVisible` → `FormulaParser.parse` → insert（`DuplicateKeyException`→409 `:70-72`） |
| 34 | PUT `/api/computed-points/{id}` | `@SaCheckRole` `:49` | 同上 | `ComputedPoint` | `update`:79 → `mustGetOwned`（租户+站点+404 语义）→ `validate` → 逐字段覆盖（**siteId 不生效**）→ `updateById` |
| 35 | DELETE `/api/computed-points/{id}` | `@SaCheckRole` `:56` | `id` | `Result<Void>` | `delete`:103 → `mustGetOwned` → 逻辑删 |
| 36 | GET `/api/computed-points/values` | 无注解 | `siteId`、`code`、`start?`/`end?`（ISO DATE_TIME） | `List<{time,value,unit}>` | `values`:114 → 取点位（enabled=1）→ 窗口对齐（day 取整自然日）→ 逐引用 metric 调 `DashboardQueryService.hourlySiteSeries`（`:391`）→ 逐桶 `FormulaParser.eval` → day 折叠 `foldByDay`:173 |

**合计 36 个端点**（站点 4 + 用户站点 2 + 设备 8 + 生命周期 5 + 产品 6 + 物模型 6 + 虚拟点 5）。

---

## 3. 核心业务逻辑逐步说明

### 3.1 站点级数据隔离（双闸门）
1. 登录时把 `tenantId` 与可见站点集合写入 Sa-Token 会话（`common/context/TenantContextHolder.java:35-45`；超管 **不写键** = 全可见）。
2. 每请求 `TenantContextInterceptor` 恢复进 ThreadLocal（`common/config/TenantContextInterceptor.java:22-31`），`afterCompletion` 清理（`:35-40`）。
3. 业务层统一调 `TenantContext.assertSiteVisible(siteId)`（`common/context/TenantContext.java:90-103`）：`null` 放行、`0` 放行（全局默认方案）、`visible==null`（超管）放行、否则必须命中集合，失败抛 `SecurityException` → 403（`GlobalExceptionHandler:65-69`）。
4. 列表类查询另加租户过滤：`SiteServiceImpl:101-103`、`DeviceInstanceService:44-46`、`DeviceInstanceService:51-54`（无 siteId 时按可见集合 IN，空集用 `-1L` 兜底）。
5. 角色语义（`SiteServiceImpl:58-89`）：`username=admin` 或 `SUPER_ADMIN` → `null`（不过滤）；`admin` 角色 → 显式返回本租户全部站点 ID（避免下游把 null 当超管）；其余 → `user_site` 绑定集合。

### 3.2 设备生命周期状态机（运行态 vs 资产态）
```
                  create(注册)                heartbeat(遥测)
   [无] ───────────────► offline ──────────────────► online
                            ▲                          │
                            │  OfflineScanService      │ (last_heartbeat < now-15min)
                            └──────────────────────────┘
   online/offline ──scrap(终态)──► scrapped + deleted=1 + 吊销 Key（不可逆）
   any ──delete(逻辑删)──► deleted=1（不吊销 Key）
```
- 运行态写入点：`TelemetryBuffer.persistBatch:186-193`（合并心跳 + 10s 节流，`UPDATE ... SET status='online' WHERE sn=?`）；`OfflineScanService.scanOffline:33-46`（`@Scheduled(fixedRate=5min)`，阈值 `now - offlineCycle*5min`，仅 `status='online'` 且 `last_heartbeat < threshold`）。
- 资产态：`DeviceLifecycleService.scrap:57-74`，事务内 5 步（改状态 → 吊销密钥 → 档案 → 事件 → 逻辑删）。
- 缺口：`DeviceLifecycleEvent.OFFLINE` 常量存在（`DeviceLifecycleEvent.java:22`）但**从未产生**；`activate/bind/unbind` 同样无写入方。事件流实际只有 `register`（`DeviceInstanceService:117-128`）与 `scrap`（`DeviceLifecycleService:71`）。

### 3.3 物模型版本化（`ThingModelService`）
1. `validate`（`:52-88`）：字节级 512KB 上限 → Jackson 解析（失败只回「不是合法 JSON」，不回透 parser 细节）→ 逐区块最小字段（properties: metric/name/dataType；functions: code/name；events: type/name）→ 三个区块至少一个非空；错误全量聚合后一次抛出。
2. `publish`（`:98-124`）：validate → 取上一版 `latest` → `removedProperties`（上一版有、新版无的 metric 集合）→ 非空且未 `force` 则拒绝；`force` 时写 `compatNote`；`versionNo = prev+1`；`tenantId` 取上下文（兜底 1）。
3. 快照只写 `thing_model_version`，**不回写** `product_template.thing_model_json`（`:120` 只有 versionMapper.insert）。
4. 读路径：`latest`/`versions` 仅按 `product_id` 过滤，无租户条件（`:127-139`）。

### 3.4 寄存器映射与解码契约
- 写入：`ThingModelService.saveRegisterMap:148-183`：条数 ≤200 → 逐条校验 metric 非空、`registerAddr ∈ [1,65535]`、`scale ∈ [0,6]`、type 默认 `holding` → **地址**查重（`:168-173`）→ 先删后插（`id` 置 null、tenantId 取上下文）。
- 读取：`RegisterMapCache.byProduct:48-71`（TTL 5min `:23`、容量 10000 超限清空 `:66-68`）→ `ModbusRtuCodec` 消费（`iot/protocol/ModbusRtuCodec.java:81-89`）；`evict`（`:74-77`）**无任何调用方**。
- 解码后的统一帧 `device/decoder/TelemetryFrame(sn, metric, value, ts)`（`decoder/TelemetryFrame.java:14`）由 iot 侧各 codec 产出（MqttJsonCodec/ModbusRtuCodec/Iec104Codec），再 `TelemetryReportRequest` 回灌到 device 域（`iot/mqtt/TelemetryInboundHandler.java:123-131`）。

### 3.5 遥测摄入管道（device 域部分）
1. HTTP：`DeviceInstanceController.report:94-101` → `TelemetryService.report(req, key)`：`verifyForSn(key, sn)` 失败即 401（`:58-60`）。
2. MQTT：`TelemetryInboundHandler`（已认证）→ `report(req)`（不带 key，`:46-48`）。
3. `doReport`（`:65-86`）：`TelemetryBuffer.offer` 返回 false ⇒ 404「设备未注册」；命中 `STATE_METRICS={soc,activePower,temperature}`（`:35`）才写 Redis，经 Resilience4j 断路器 `redisState`（`:91-96`），OPEN 时静默跳过（`:77-79`）。
4. `TelemetryBuffer`：`ArrayBlockingQueue(20000)`（`:56-57`、`:90-93`）；满则丢最旧并计数（`:106-118`）；`@Scheduled(fixedDelay=500)` 批量 drain 500 条（`:125-154`）；`persistBatch`（`:162-212`）在一个短事务内 batch INSERT `device_telemetry` + 合并 UPDATE 心跳；随后**事务外**逐帧 `ChainAlertEvaluator.evaluate`（`:199-210`）；失败整批回灌队尾（`:138-152`）。
5. 设备解析缓存：`resolveDevice`（`:255-272`）5min 正缓存 / 30s 负缓存，两种 TTL 均由 `purgeExpiredCache` 清理（`:278-288`）。
6. SN → 设备的时间戳解析 `parseFrameTime`（`:236-247`）：仅接受 `yyyy-MM-ddTHH:mm:ss`（无时区、无毫秒）与 `yyyy-MM-dd HH:mm:ss`，其余静默回退为服务端接收时间。

### 3.6 计费取数（本切片内的实现）`TelemetryTariffComputeServiceImpl`
1. `findMeterSns`（`:123-133`）：`product_template.category='meter'` 的产品 ID 集合 → 站点下 `product_id IN (...)` 的设备 SN。
2. `buildHourlyIntervals`（`:139-188`）：单条 SQL 取 `[dayStart, dayStart+1d]`（闭区间）的 `importKwh`，按 `device_sn, time` 排序 → 分表 `diffPerMeter`（`:199-...`）：桶 h 增量 = last(h) − last(h−1)，首读数作基线，负增量钳 0，次日 00:00 读数差计入 hour 23，否则按平均小时增量外推尾段。
3. 需量：`queryMaxMetric`（`:261-276`）`MAX(value)` of `activePower`。
4. 汇总进 `TouComputeResult`（`:80-88`），电量与需量全程 `double`。

### 3.7 虚拟点位求值（`ComputedPointService`）
1. `validate`（`:200-224`）：siteId 非空、code 正则 `[a-zA-Z0-9_.]{1,64}`、name 非空、period ∈ {hour,day}、aggregation ∈ {SUM,AVG}、`day` 只允许 `SUM`；缺省补 hour/SUM。
2. 保存时 `FormulaParser.parse` 预解析（`:62`、`:82`），语法错误 → 400（`:227-233`）。
3. `values`（`:114-167`）：`assertSiteVisible` → 查 enabled=1 的点位（404 语义）→ 默认窗口 `[now-24h, 下一整点)` → day 粒度把两端截到自然日边界（`:130-136`，窗口不足一天返回空）→ 每个引用 metric 拉 `hourlySiteSeries`（`DashboardQueryService:391-435`，聚合列由 `aggCol` 映射：AVG→`AVG(avg_value)`、SUM→`SUM(sum_value)`，并补最近两小时原表直查）→ union 时间键 → 逐桶 eval（缺数/除零 → null）→ day 折叠 `foldByDay:173-190`（24 小时任一缺数则整日 null）。
4. 精度：输出 `setScale(2, HALF_UP)`（`:195`），除法则 `divide(...,6)`（`FormulaParser:103`）。

### 3.8 定时任务（本切片）
| 任务 | 位置 | 频率 | 说明 |
|---|---|---|---|
| 遥测批量落库 | `TelemetryBuffer.flush` `:125` | fixedDelay 500ms | 单线程，批 500，失败回灌 |
| 设备离线扫描 | `OfflineScanService.scanOffline` `:33` | fixedRate 5min | 单条 UPDATE，复检 last_heartbeat 防竞态 |
| 聚合层刷新 | `TelemetryAggRefreshService.refreshAggs` `:26` | fixedRate 5min，initialDelay 60s | `SELECT refresh_telemetry_aggs()`，TS 路径为 no-op |
| 调度线程池 | `application.yml:13-15` | pool size 4 | 与账单/工单等长任务共享 4 线程 |

### 3.9 迁移链要点
- V10：`thing_model_version`（`UNIQUE(product_id, version_no)`，`:19`）+ `thing_register_map`（`UNIQUE(product_id, metric)`，`:33`，**地址不唯一约束**）。
- V12：`device_asset_record`、`device_lifecycle_event`，均只按 `(device_id, time DESC)` 建索引（`:20`、`:31`）。
- V23：`device_telemetry` 幂等转 hypertable（4 分支跳过语义，`:23-45`，1 天 chunk）。
- V24→V25→V29：`computed_point` 建表（`UNIQUE(site_id, code)`）→ 时间列 `TIMESTAMPTZ→TIMESTAMP` 对齐 pgjdbc → 唯一约束改为 `WHERE deleted=0` 的部分索引。
- V34：只覆盖 `one_line_diagram/report_template/emission_factor` 三张表，**未覆盖 `device_instance.sn`**（`:7-15`）。

---

## 4. 数据流

### 4.1 站点
```
Sites.vue (frontend/src/views/admin/Sites.vue)
  loadSites:162 → api/site.ts listSites:42 → GET /api/sites
     → SiteController.page:53 → SiteServiceImpl.pageVisibleSites:96
       → sys_user / sys_role / user_site / site (LambdaQueryWrapper, 逻辑删自动附加 deleted=0)
     → 每行并发 GET /api/evcs/pricing（Sites.vue:175）
  新建/编辑: onSave:229 → POST /api/sites | PUT /api/sites/{id} → saveSite → site(insert|updateById)
  删除: onDelete:311 → DELETE /api/sites/{id} → deleteSite → site.deleted=1
用户-站点：views/admin/UserSites.vue → api/userSite.ts:8/12 → UserSiteController → user_site(delete all + insert)
```
表：`site`、`user_site`、`sys_user`、`sys_role`。

### 4.2 设备
```
admin/Devices.vue loadDevices:140 → api/device.ts listDevices:19 → GET /api/devices?siteId
   → DeviceInstanceService.list:40 → device_instance
DeviceDetail.vue reload:137 → api/deviceDetail.ts getDevice:18 → GET /api/devices/{id}
   loadState:147 → GET /api/devices/{id}/state → Redis HASH device:state:{sn}
   DeviceLifecycleCard → /api/devices/{id}/asset-records|lifecycle-events|scrap
   DeviceKeysCard → /api/device-auth/devices/{id}/keys（iot 切片）
   onSend:158 → POST /api/devices/{id}/command → DeviceCommandService → device_command_log + MQTT 出站
DeviceWizard.vue submit:180 → POST /api/devices → 再 POST /api/device-auth/devices/{id}/keys
```
遥测入站：
```
设备 ──MQTT topic energy/{sn}/telemetry──► TelemetryInboundHandler:57
        └─(bus 开启)─► Kafka energy.telemetry.raw ─► TelemetryBusConsumer ─► TelemetryService.report
        └─(bus 关闭)──────────────────────────────► TelemetryService.report
设备 ──HTTP POST /api/devices/telemetry (Bearer API-Key)──► TelemetryService.report(req,key)
TelemetryBuffer.flush(500ms) ─► device_telemetry (hypertable) + device_instance.last_heartbeat/status
                              ─► ChainAlertEvaluator（告警域）
                              ─► RealtimePushService.telemetryTick（SSE 通道 /api/realtime/stream）
```
表：`device_instance`、`device_command_log`、`device_telemetry`、`device_asset_record`、`device_lifecycle_event`。

### 4.3 物模型 / 产品
```
admin/Products.vue
  listProducts() → GET /api/devices/products → product_template
  onSaveProduct:267 → POST|PUT /api/devices/products → product_template（含 thing_model_json 直写）
  openThingModel:299（读 row.thingModelJson 作草稿）
    doValidate:311 → POST .../thing-model/validate → ThingModelService.validate
    doPublish:319 → POST .../thing-model/publish → thing_model_version（仅快照，不回写 product_template）
    versions → GET .../thing-model/versions
  openRegisterMap / doSaveRegisterMap:... → GET|POST .../thing-model/register-map → thing_register_map
     → RegisterMapCache(5min) → ModbusRtuCodec 解码（iot 域）
```
表：`product_template`、`thing_model_version`、`thing_register_map`。

### 4.4 虚拟点位
```
views/compute/Points.vue（/api/computed-points 主入口）
  listSites → listComputedPoints(siteId) → GET /api/computed-points → computed_point
  save → POST|PUT → ComputedPointService.create/update → FormulaParser.parse → computed_point
  showCurve → GET /api/computed-points/values → hourlySiteSeries
      → hourly_telemetry_agg / daily_telemetry_agg（物化视图或 TS 连续聚合）
      → 兜底 device_telemetry（最近两小时盲区）
components/ComputedPointCard.vue（能耗页卡片）同一套 API
```
表/视图：`computed_point`、`hourly_telemetry_agg`、`daily_telemetry_agg`、`device_telemetry`。

**MQTT topic**：`energy/{sn}/telemetry`（入站，`TelemetryInboundHandler:snFromTopic`）；命令出站 topic 在 iot 域（`MqttCommandTransmitter`，本切片只依赖 SPI）。
**Kafka topic**：`energy.telemetry.raw`（`energy.bus.topic-telemetry`，`TelemetryBusConsumer:46`）。
**SSE 通道**：`/api/realtime/stream`，遥测冲刷后 1s 节流发 `telemetry.tick`（`TelemetryBuffer:215-226`）。

---

## 5. 问题清单

### P1（严重）

**P1-1 设备删除/报废后同 SN 无法重建，且返回 500 而非可读错误**
- 证据：`backend/src/main/resources/db/migration/V1__init_schema.sql:126`（`sn VARCHAR(128) NOT NULL UNIQUE`，普通唯一约束）；
  `V34__softdelete_unique_partial.sql:7-15` 只把 3 张新表改为部分索引，未覆盖 `device_instance.sn`；
  `backend/src/main/java/com/energy/device/service/DeviceInstanceService.java:100-104` 预查走 MyBatis-Plus 逻辑删过滤（已删行不可见 → 计数 0）→ `:115 insert` 命中 DB 唯一约束 → `DuplicateKeyException`；
  `backend/src/main/java/com/energy/common/exception/GlobalExceptionHandler.java:152-160` 无 `DuplicateKeyException` 分支 → 落到兜底 500「系统内部错误」。
- 影响：报废/误删后重新接入同一台物理设备必然失败，且运维看不到任何可行动信息；报废是终态但设备仍可能返修复用。
- 建议：迁新增 `CREATE UNIQUE INDEX ... ON device_instance(sn) WHERE deleted=0`（与 V29/V34 同构），并在 `create/update` 捕获 `DuplicateKeyException` 转 409。

**P1-2 `PUT /api/devices/{id}` 不校验目标站点归属，可把设备挂到任意站点（含跨租户）且 tenantId 不跟随**
- 证据：`backend/src/main/java/com/energy/device/service/DeviceInstanceService.java:139-152`：`getById(id)` 只校验**旧**站点，随后 `BeanUtils.copyProperties(req, entity)`（`:148`）直接覆盖 `siteId/productId`，全程无 `assertSiteVisible(req.getSiteId())`，也未重算 `tenantId`。
  对比 `create`：`:99` 明确 `assertSiteVisible(req.getSiteId())`。
- 影响：超管视角下可把 A 租户设备改挂到 B 租户站点，`device_instance.tenant_id` 仍是 A → 站点维度统计/计费（按 siteId 聚合，见 `DashboardQueryService.snsOfSite:550-555`、`TelemetryTariffComputeServiceImpl.findMeterSns:123-133`）出现跨租户串数；且 `siteId` 可指向不存在/已删站点（库内无外键）。
- 建议：`update` 内补 `assertSiteVisible(req.getSiteId())` + 站点存在性校验；站点变更时按站点重算 tenantId 或禁止跨租户变更。

**P1-3 删除「电表」产品模板会让其下电表静默退出计费（电量按 0 计）**
- 证据：`backend/src/main/java/com/energy/device/service/ProductTemplateService.java:96-98`（`delete` 仅逻辑删，不检查 `device_instance.product_id` 引用）；
  `backend/src/main/java/com/energy/device/service/TelemetryTariffComputeServiceImpl.java:123-133`：计费电表集合 = `product_template.category='meter'` 的产品 ID → `device_instance.product_id IN (...)`；产品被逻辑删后该查询不再返回它，电表设备全部落榜。
- 影响：日账单 `importKwh` 直接为 0（`buildHourlyIntervals` 返回全 0 区间），账单静默少计，且前端确认弹窗反而告知「已接入该产品的设备不受影响」（`frontend/src/views/admin/Products.vue:285`）。
- 建议：删除前统计引用设备数并阻断（或要求先迁移设备）；计费口径改为「设备快照品类」而非实时 join 产品表。

**P1-4 物模型存在双写源且发布不回写产品模板，草稿/生效版本会自相矛盾**
- 证据：`backend/src/main/java/com/energy/device/thingmodel/ThingModelService.java:120`（publish 只 `versionMapper.insert`，无 `product_template` 更新）；
  `frontend/src/views/admin/Products.vue:296`（草稿取自 `row.thingModelJson`，即 `product_template.thing_model_json`），版本取自 `thing_model_version`；
  `frontend/src/views/admin/Products.vue:231`（`draftDirty = draftJson !== baselineJson` 基线也是产品 JSON）；
  `backend/src/main/java/com/energy/device/service/ProductTemplateService.java:83-89`（`update` 可任意直写 `thingModelJson`，不经 `validate`，不产生版本）。
- 影响：① 发布 v2 后重开弹窗，草稿回退到产品表里的旧 JSON，同时页面显示「当前生效版本 v2」；② 「草稿与当前版本一致」判定用的是另一份数据，可能误报；③ 两个入口（产品表单输入框 / 物模型发布）都能改物模型，设备侧到底以哪份为准无明确约定。
- 建议：二者收敛为单一事实源——publish 成功后同步 `product_template.thing_model_json`（同一事务），或彻底移除产品表单里的 JSON 字段只保留发布通道；读取草稿一律取 `latest.modelJson`。

**P1-5 设备侧时间戳格式不匹配时静默回退为服务器时间（影响计费时间桶）**
- 证据：`backend/src/main/java/com/energy/device/service/TelemetryBuffer.java:236-247`：只接受 `yyyy-MM-ddTHH:mm:ss` 与 `yyyy-MM-dd HH:mm:ss`；
  `:169` 写库时 `Timestamp.valueOf(parseFrameTime(req.getTs(), now))`；
  `backend/src/main/java/com/energy/device/dto/TelemetryReportRequest.java:32-33`（`ts` 为自由 String，无格式校验）。
- 影响：设备/网关普遍上报 `2026-11-05T10:00:00Z`、`...123Z`、`+08:00` 等带时区或带毫秒写法 → 解析异常 → 断网补传帧被写成「冲刷时刻」，`device_telemetry.time` 整体偏移到入库时间；下游 `TelemetryTariffComputeServiceImpl` 的逐小时差分（`:139-188`）与虚拟点位分桶全部按错误时间归属。
- 建议：改用 `OffsetDateTime.parse` / `Instant.parse` 兜底链并显式声明时区，解析失败应拒绝该帧（或打 WARN + 计入指标），而不是静默改写。

### P2（一般）

**P2-1 站点更新会把停用站点静默改回启用**
`backend/src/main/java/com/energy/site/service/impl/SiteServiceImpl.java:132`：`site.setStatus(req.getStatus() == null ? 1 : req.getStatus())` 对新增/更新共用；`updateById` 只跳过 null，而这里已被填成 1。任何不带 `status` 的 PUT（第三方、脚本、旧前端）都会把 `status=0` 的站点重新启用。

**P2-2 站点字段无枚举/长度校验**
`backend/src/main/java/com/energy/site/dto/SiteSaveReq.java:24-29`：`type` 仅 `@NotBlank`（注释声明 factory/evcs/home，无 `@Pattern`）；`name` 无 `@Size`。DB 列为 `VARCHAR(16)` / `VARCHAR(128)`（`V1__init_schema.sql:86-87`）→ 非法 type 入库后前端字典显示原文（`Sites.vue:23`），超长值触发 DB 异常 → 500。

**P2-3 删除站点不检查关联设备/绑定，留下半悬挂数据**
`backend/src/main/java/com/energy/site/service/impl/SiteServiceImpl.java:153-157` 仅逻辑删 `site`；`device_instance.site_id`、`user_site.site_id` 无外键（`V1__init_schema.sql:98-103`、`:121-135`）。站点删除后设备仍可见（`DeviceInstanceService.list` 只按 tenant/visible 过滤），前端站点名降级为 `#id`（`Devices.vue:136-138`），计费/看板继续按该 siteId 聚合。

**P2-4 站点列表 N+1 HTTP：每行一次定价请求**
`frontend/src/views/admin/Sites.vue:172-186`：`Promise.all(rows.map(getEvcsPricing))`。`DeviceWizard`/`Devices.vue`/`DeviceDetail.vue` 拉站点都用 `pageSize: 100/200/500`（`Devices.vue:115`、`DeviceWizard.vue:149`、`DeviceDetail.vue:114`），站点多时一次列表 = 数百并发请求，且 `pageSize` 无服务端上限约束（仅 MP 全局 500，`MybatisPlusConfig.java:26`）。

**P2-5 设备列表接口无分页，前端用客户端切片伪装分页**
`backend/src/main/java/com/energy/device/controller/DeviceInstanceController.java:41-46` + `service/DeviceInstanceService.java:63`（`selectList` 全量返回，无 limit）；`frontend/src/views/admin/Devices.vue:140-155` 先拉全量再 `slice`。设备上千时单次响应含全部实体（含 `tenantId`、`deleted`），移动端/弱网不可用。

**P2-6 同一「新建设备」动作，两处默认协议不一致**
`frontend/src/views/wizard/DeviceWizard.vue:144` 默认 `protocol='modbus'` 并随请求提交；`frontend/src/views/admin/Devices.vue:194-199` 的 payload 不含 protocol → 后端 `DeviceInstanceService.java:107-109` 兜底 `"mqtt"`。协议决定编解码分支（`MqttJsonCodec` / `ModbusRtuCodec`）与命令编码（`DeviceCommandService:71-75`），默认值不一致会导致接错解码器。

**P2-7 设备命令结果永远停在 pending，且没有命令日志查询端点**
`backend/src/main/java/com/energy/device/service/DeviceCommandService.java:82` 写 `pending`，仅在发布失败时 `markFailed:107-110`；全仓无 ACK/回执处理把 result 置 `success`（grep `DeviceCommandLog` 只有写入方）。也没有任何 GET 端点暴露 `device_command_log`，而前端提示「执行结果以 device_command_log 为准」（`frontend/src/views/device/DeviceDetail.vue:181`）——用户无从核对。

**P2-8 命令发布失败仍返回 200 + logId**
`backend/src/main/java/com/energy/device/service/DeviceCommandService.java:86-103`：`sendEncoded` 抛异常被捕获、置 failed、**不重抛**，`markFailed` 后照常返回 `cmdLog.getId()`。前端据此显示「指令已受理」（`DeviceDetail.vue:180-181`），把确定失败当成功。建议改为返回含 `result` 字段的对象或失败时抛业务异常。

**P2-9 生命周期 offline 事件从不产生，「事件流」与文档不符**
`backend/src/main/java/com/energy/device/lifecycle/DeviceLifecycleEvent.java:11-23` 定义 6 类事件（注释要求「离线事件必须带原因」），`DeviceLifecycleService.java:39-41` 白名单也含 offline；但唯一写入方是 `DeviceInstanceService:117-128`(register) 与 `DeviceLifecycleService:71`(scrap)，`OfflineScanService.java:33-46` 只更新 `status`。前端事件页因此永远只有注册/报废。

**P2-10 删除设备不吊销 API-Key（报废才吊销）**
`backend/src/main/java/com/energy/device/service/DeviceInstanceService.java:159-162` 仅逻辑删；`DeviceLifecycleService.java:68` 报废路径才 `revokeActiveKeysForDevice`。被删设备的密钥仍处 `active`（`iot/auth/DeviceApiKeyService`），EMQX 认证侧是否仍放行需 iot 切片确认——存在「设备已删除但密钥可继续认证」的口径分裂。

**P2-11 `Empty catch`：注册生命周期留痕失败完全静默**
`backend/src/main/java/com/energy/device/service/DeviceInstanceService.java:126-128`：`catch (Exception e) { /* 注释 */ }`，连日志都没有。审计链断裂时无任何可观测痕迹（违反「catch 后至少打日志」约定）。

**P2-12 产品模板无租户隔离，`tenantId` 从不赋值**
`backend/src/main/java/com/energy/device/service/ProductTemplateService.java:41-44`（`list()` 全表）、`:66-74`（create 不设 tenantId → 依赖 DB DEFAULT 1）、`:29-34`（按品类也无租户条件）。当前白标单租户下不爆，但多租户时 A 租户能读到 B 的产品与物模型，且新模板一律落在 tenant 1。

**P2-13 物模型版本号并发冲突 → 500；版本查询跨租户**
`backend/src/main/java/com/energy/device/thingmodel/ThingModelService.java:116-120`：`versionNo = prev.getVersionNo()+1` 为「读-改-写」，并发发布命中 `UNIQUE(product_id, version_no)`（`V10__m2_thing_model.sql:19`）→ `DuplicateKeyException` → 500；`latest:127-132`、`versions:135-139` 都只按 `product_id` 过滤，无 tenantId。

**P2-14 寄存器映射：metric 重复未校验（DB 唯一约束 → 500），且保存后缓存不失效**
`backend/src/main/java/com/energy/device/thingmodel/ThingModelService.java:168-182` 只查重 `registerAddr`；`V10__m2_thing_model.sql:33` 有 `UNIQUE(product_id, metric)` → 同名指标两次 → `DuplicateKeyException` → 500。
缓存侧：`backend/src/main/java/com/energy/device/thingmodel/RegisterMapCache.java:74-77` 的 `evict` **无调用方** → 保存后最长 5 分钟（`:23`）解码仍用旧映射，现场会看到「改了映射没生效」。

**P2-15 虚拟点位 `update` 静默忽略 siteId 变更**
`backend/src/main/java/com/energy/compute/ComputedPointService.java:200-203` 要求 `req.siteId` 非空，但 `:83-92` 的字段覆盖列表里**没有** `setSiteId` → 前端/脚本试图把点位换站点时会「保存成功但没变化」。同时 `:83` 允许改 `code`（前端禁用，`Points.vue:54`），而 `code` 是其他点位表达式 `{code}` 的引用键，改名会让引用静默失效（取数时 `hourlySiteSeries` 空序列 → 全 null）。

**P2-16 虚拟点位取数 N×3 查询（无批量）**
`backend/src/main/java/com/energy/compute/ComputedPointService.java:144-149`：对每个引用 metric 调一次 `DashboardQueryService.hourlySiteSeries`（`:391-435`），而该方法每次都执行 `snsOfSite`（`:550-555`，全设备查询）+ 聚合视图查询 + 原表兜底查询。一个 5 引用、窗口覆盖最近 24h 的点位 = ≥15 次 SQL。

**P2-17 电量/需量全程 double 累加，破坏库表 NUMERIC 精度口径**
`backend/src/main/java/com/energy/device/service/TelemetryTariffComputeServiceImpl.java:170,172,199-200,227,242,246-248,261-280`：`double[]` 逐桶累加、`.doubleValue()` 转换、`round2(double)`。`device_telemetry.value` 为 `NUMERIC(18,4)`（`V1__init_schema.sql:150-153`），多表多桶累加后与 NUMERIC 直算存在末位偏差，且丢失第 5 位；需量直接进电费（`round2(maxDemand)` `:87`）。建议全程 `BigDecimal`。

**P2-18 模块规则与角色注解冲突（asset 模块用户可见菜单但写操作 403）**
`backend/src/main/java/com/energy/common/config/ModuleAccessRules.java:163-164`（站点写 `anyOf(admin,asset)`）、`:99`（设备写 `anyOf(admin,asset)`）与 `SiteController.java:68/83/98`、`DeviceInstanceController.java:55/62/70`、`DeviceLifecycleController.java:66/79` 的 `@SaCheckRole({"SUPER_ADMIN","admin"})` 双重门禁。`SiteServiceImpl:139-141` 注释也自称「站点写放开给 asset 积木」。结果：只有 asset 模块、无 admin 角色的租户用户能看到「站点管理/设备管理」菜单并点击新建，提交必 403（`GlobalExceptionHandler:77-80`）。

**P2-19 用户-站点绑定未去重/未做数量上限，重复 ID 触发唯一约束 500**
`backend/src/main/java/com/energy/site/service/impl/UserSiteServiceImpl.java:52-57` 逐条 insert；`V1__init_schema.sql:102` `UNIQUE(user_id, site_id)`。请求体重复 siteId（前端多选理论上不会，但 API 可被直接调用）→ `DuplicateKeyException` → 500。同时 `ensureScoped:86-93` 对每个 siteId 一次 `selectById`（N+1）。另：`ensureScopedUser:101-105` 中 `tid.equals(...)` 在会话缺 tenantId 时 NPE（`isTenantScoped` 只判非超管，`TenantContextHolder.java:130-132`）。

**P2-20 前端把站点/设备权限用 `isAdmin = role==='admin'` 硬编码，配 SUPER_ADMIN 语义靠登录映射**
`frontend/src/stores/user.ts:60`：`isAdmin = role === 'admin'`，而 `role` 由登录响应 roles 是否含 `SUPER_ADMIN|admin` 映射（`:73`）。设备详情页的「远程指令 / 登记档案 / 报废 / 签发密钥」按钮全依赖此值（`DeviceDetail.vue:57/97`、`DeviceLifecycleCard.vue:7-8`、`DeviceKeysCard.vue:7`）。若 `/auth/me` 恢复路径未回填 roles（`:20` 注释已承认 rawRoles 可能缺失），超管会看不到管理按钮；反之若某租户自定义角色叫 admin 但后端未授予同名角色码，则出现「看得到按钮、点了 403」。

### P3（轻微）

- **P3-1** `DeviceInstanceService.getBySn:87-90` 无任何调用方（死代码，且无租户/逻辑删之外的守卫）。同 `decoder/TelemetryFrame` 仅作 iot 域契约（保留合理）。
- **P3-2** `DeviceLifecycleController.summary:92-94` 为取两个计数拉两次全量列表再 `size()`；应改 `selectCount`。
- **P3-3** 前端档案/报废表单占位提示「留空记当前登录账号」（`DeviceLifecycleCard.vue:65,89`），后端从不填充 operator（`DeviceLifecycleService.java:97,111`）→ 留空即 null。
- **P3-4** 设备详情页 `reload:137-145` 中 `getDevice` 抛错时 `void loadState()` 不执行，且异常沿 `onMounted` 冒泡为 unhandled rejection；报废后 `getDevice` 404（逻辑删），页面停留在旧数据（`DeviceLifecycleCard.vue:212` emit 后 `DeviceDetail.vue:50` 触发 reload）。
- **P3-5** `GET /api/devices` 直接返回实体，暴露 `tenantId`、`deleted`（`DeviceInstanceController.java:42-46`），与 `SiteVO` 的脱敏风格不一致。
- **P3-6** 前端 `api/device.ts:4-14` `Device` 接口声明了后端不存在的 `soc`/`powerKw` 字段（`api/device.ts:12-13`），且 `updateStrategy:35-37` 指向 ai 域端点（跨切片，仅记录）。
- **P3-7** 实时状态只有 3 个白名单指标（`TelemetryService.java:35`），设备详情页对只上报电量类指标的设备永远显示「暂无上报数据」（`DeviceDetail.vue:40-42`）。
- **P3-8** `TelemetryBuffer.parseFrameTime` 接受未来时间戳（无上限校验），设备时钟异常会在 hypertable 产生远期 chunk。
- **P3-9** `device_telemetry.value NUMERIC(18,4)` vs `TelemetryReportRequest.value` 无 `@Digits`/范围校验（`TelemetryReportRequest.java:29-30`）→ 超精度被静默舍入、超范围 500。
- **P3-10** `DeviceCommandService.java:74` 生成的 `requestId`（UUID 前 16 位）只传给编码器，未落库、未回传 → 命令与设备响应无法关联，所谓「幂等/关联响应」不可用。
- **P3-11** `ComputedPointCard.vue:85` 的聚合单选仅在 day 时 `disabled` 而未重置，先选 AVG 再切 day 会提交非法组合 → 后端 400（`ComputedPointService.java:219-221`）；`Points.vue:180` 有前端兜底，两处实现不一致。
- **P3-12** 虚拟点位 UI 的写操作按钮未按角色隐藏（`ComputedPointCard.vue:31-33,56-58`），非 admin 用户点击才 403（后端 `ComputedPointController:42/49/56`）。
- **P3-13** 虚拟点位 `create` 不校验 siteId 是否真实存在（`ComputedPointService.java:61` 只过可见性，`siteId=0` 也被放行，见 `TenantContext.java:95-97`）→ 可产生孤儿点位。
- **P3-14** `SiteServiceImpl.pageVisibleSites:104-108` 对 admin 角色先全表查本租户站点再拼 `IN(ids)`（`:81`），双查询 + 大 IN 列表；可直接用子查询/`tenant_id` 等价表达。
- **P3-15** `ThingModelController.validate:44-47` 的 `productId` 路径变量完全未使用（校验与产品无关），契约上易误解。
- **P3-16** 时区口径（推断）：`docker-compose.yml:70-95` 与 `backend/Dockerfile:3-8` 均未设置 `TZ`/`-Duser.timezone`，容器默认 UTC；`device_telemetry.time` 为 `TIMESTAMPTZ`（`V1__init_schema.sql:150`）而 `computed_point` 为无时区 `TIMESTAMP`（`V25:12-14`），`LocalDateTime.now()` 在 UTC 容器取值 → 与设备侧 GMT+8 时间串混存。需在部署侧显式钉 TZ 并统一时间列类型。[INFERENCE：未实际部署验证 JVM 时区]

### P0（致命）
本切片未发现可直接导致数据全毁/绕过认证的 P0。（遥测匿名端点已强制设备 API-Key 校验，`TelemetryService:57-62`；全量接口登录由 `SaTokenConfigure:55-57` 拦截。）

---

## 6. 前后端契约不一致（单列）

| # | 前端 | 后端 | 结论 |
|---|---|---|---|
| 1 | `views/admin/Products.vue:296` 草稿取 `product.thingModelJson` | `thing_model_version.modelJson` 为「生效版本」 | 双源不一致（见 P1-4） |
| 2 | `views/admin/Products.vue:285` 删除产品提示「已接入设备不受影响」 | 后端删除后计费/产品关联断链（P1-3） | 文案与事实相反 |
| 3 | `components/device/DeviceLifecycleCard.vue:65,89`「留空记当前登录账号」 | `DeviceLifecycleService:97` 不填充 | 文案虚假 |
| 4 | `DeviceDetail.vue:181`「执行结果以 device_command_log 为准」 | 无查询该表的端点；result 永为 pending | 无兑现路径 |
| 5 | `DeviceWizard.vue:144` 默认 modbus | `Devices.vue` 不传 → 后端默认 mqtt（`DeviceInstanceService:107-109`） | 默认值不一致 |
| 6 | `ComputedPointCard.vue:85` 允许 day+AVG 组合提交 | 后端 400 `day 粒度仅支持 SUM` | 前端校验缺口 |
| 7 | `api/computedPoint.ts:33` `updateComputedPoint(id, form)` 携带 siteId | `ComputedPointService:83-92` 不写 siteId | 静默无效字段 |
| 8 | `api/device.ts:12-13` `Device.soc/powerKw` | `DeviceInstance` 实体无此字段 | 契约噪音 |
| 9 | 前端站点类型字典 3 种（`Sites.vue:151-155`） | 后端仅 `@NotBlank`，不限制取值 | 字典非强约束 |
| 10 | 菜单/路由 `asset` 模块可写站点设备（`ModuleAccessRules:99,163`） | 控制器 `@SaCheckRole(admin)` | 可见 ≠ 可写（P2-18） |

---

## 7. 附：本切片涉及的库表/视图统计

业务表 **11** 张：`site`、`user_site`、`device_instance`、`product_template`、`device_command_log`、`device_telemetry`、`device_asset_record`、`device_lifecycle_event`、`thing_model_version`、`thing_register_map`、`computed_point`；
聚合视图 **2** 个：`hourly_telemetry_agg`、`daily_telemetry_agg`（V5 双路径 / V23 hypertable 固化）；
外部依赖存储：Redis HASH `device:state:{sn}`（TTL 默认 60s，`application.yml:56`）。
