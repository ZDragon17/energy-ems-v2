# 源枢能源管理平台（energy-ems-v2）架构总览

> 版本：2026-11-26（基线 39864e1） · 基于双角色后台分离 / 积木化授权 / 资产自助划界后的终态
> 技术栈：Spring Boot 4.1.3 · JDK21 · PostgreSQL/TimescaleDB · MyBatis-Plus · Sa-Token · Flyway · Vue 3 + Element Plus · ArchUnit 模块无环冻结

---

## 一、业务架构

### 1.1 双角色模型（核心）

```
┌─ 平台方（SUPER_ADMIN 超管）────────────────────────────┐
│  定位：SaaS 运营方——卖积木、供模板、管全局              │
│  独占：平台概览 /platform、积木授权、电价模板维护、      │
│        全租户用户视角、全局角色(PLATFORM)、白标、        │
│        操作日志、用户站点绑定、产品物模型、大屏设计器    │
│  登录落地：/platform                                    │
└──────────────────────────────────────────────────────┘
┌─ 客户租户 ────────────────────────────────────────────┐
│  租户管理员（admin 角色码）：组织管理（本租户用户 +       │
│    TENANT 私有角色）、资产自助、全部已开通业务           │
│  普通用户（无角色绑定）：继承业务侧全量，组织管理不可见   │
│  登录落地：/dashboard                                   │
└──────────────────────────────────────────────────────┘
```

**总原则：资产归客户、配置归平台；模板权威在平台、实例归客户。**

### 1.2 商业模型：积木化 + 免费/付费分层

| 层级 | 积木（16 个） |
|---|---|
| FREE（5） | dashboard 监控概览 · alert 告警中心+规则 · admin 平台管理 · energy 能耗分析 · asset 资产自助 |
| PREMIUM（11） | storage 储能策略 · compute 虚拟电表 · revenue 收益结算 · reports 报表中心 · carbon 能碳 · demand 需量 · oneline 一次图 · workorder 运维工单 · evcs 光储充 · vpp 虚拟电厂 · bigscreen 数据大屏 |

授权生命周期：

```
超管签发激活码（绑定目标租户）→ 离线交付 → 租户自助激活
  → 到期自动降级（API 403 区分"未开通/已过期" + 菜单隐藏 + 平台概览提醒含已过期）
  → 续费
```

免费积木始终可用。激活码可跨租户重放防护（码绑定签发租户）、重放不缩短既有授权（SQL GREATEST）、永久授权不被短码降级。

### 1.3 功能归属划界（终态）

| 归属 | 内容 | 判定锚点 |
|---|---|---|
| **平台管理面**（超管专属） | 平台概览、积木授权、用户管理（全租户视角）、全局角色、产品物模型、白标、操作日志、用户站点绑定、大屏设计器 | `sys_role.scope=PLATFORM` + 纯 admin API 门 + 路由 `superOnly` + 菜单 /admin、/system 前缀剔除 |
| **资产自助**（客户） | 站点管理、设备管理、设备接入向导、电价方案（模板引用/自建）、告警规则 | asset 积木（FREE）；/asset/*、/alert/rules 路径 |
| **组织管理**（各自管各自的） | 用户管理、角色管理 | 客户管理员走 /org/*（只见本租户用户 + TENANT 私有角色）；平台方走 /admin/users、/system/roles（全视角 + PLATFORM 角色） |
| **业务场景** | 工商储 / 光储充 / 虚拟电厂 / 首页 | 场景切换器按顶层菜单组渲染；付费积木按租户开通显隐 |

---

## 二、数据架构

### 2.1 核心表与关键设计

| 域 | 表 | 关键字段 / 约束 |
|---|---|---|
| 认证授权 | sys_user | tenant_id；`username=admin` 为平台账号（客户不可改删） |
| | sys_role | tenant_id + **scope（PLATFORM/TENANT）**。单租户部署 tenant_id=1 无区分度，scope 才是平台/租户角色的真锚点 |
| | sys_user_role / sys_role_menu | 绑定关系；非超管只能绑定 TENANT 角色（防自我授权 SUPER_ADMIN） |
| 积木授权 | tenant_module | UNIQUE(tenant_id, module_code)；**expires_at NULL=永久**；激活即落库 |
| 电价 | tariff_scheme | **is_template**（1=平台模板，site_id 可空；0=客户站点方案）+ tenant_id + site_id；子表 tariff_tou_period / tariff_step / tariff_demand |
| 资产 | site / device_instance | 无 tenant_id 列——隔离靠 user_site 绑定 + assertSiteVisible 站点守卫 |
| 审计 | sys_operation_log | @OpLog 切面；授权签发/激活/开通/吊销全落审计 |
| 时序 | telemetry 等 | TimescaleDB 压缩 + 连续聚合 |

### 2.2 数据隔离三层

| 层 | 机制 | 适用域 |
|---|---|---|
| ① tenant_id 列 | 服务层按会话租户强制过滤/写入 | 有租户归属语义的表（user / role / tariff / tenant_module） |
| ② user_site 绑定 + assertSiteVisible | 可见站点集合守卫，超管 null=全过 | 站点资产域（设备 / 告警 / 账单等） |
| ③ scope 标志 | PLATFORM 角色对客户侧不可见、不可动（404 防探测） | 角色域 |

### 2.3 迁移与数据健康

- Flyway V1 → V103，每个迁移带影响范围与回滚语句（V93 补 `/admin/ocpp` 菜单；V94 收敛模块目录、防双计费唯一索引、计费补偿与回执清理；V95 影子设备映射；V96–V100 企业领域模型、能力引擎与并发加固；V101 遥测落库按在用设备回填站点；V102 菜单按任务重组（纯数据迁移）；V103 告警规则自动建单开关与业务凭证来源幂等索引）
- V45 顺带修复存量隐患：**种子迁移手工指定 id 未推进 BIGSERIAL 序列**（新库首次自动 insert 即撞主键 500），setval 校准 sys_role / sys_user / sys_menu 三表
- **V86/V87 计量摄入完整性（Phase 1）**：`uk_telemetry_frame(device_sn, metric, time, value)` 唯一索引保证重发帧幂等（同刻同指标不同读数是合法语义，故键含 value；507 重试不双倍计费）；`telemetry_drop_log(site_id, drop_date, dropped)` 按站点计日持久化丢弃帧，封账时 `BillingPeriodService.lockMonth` 查该表，当月有丢弃即拒绝封账。遥测入口 `offerWithStatus()` 三态返回，队列满时拒绝新帧：HTTP 回 507 且记录拒收。MQTT 直连保留当前帧重试，QoS 1 报文处理完才确认。Kafka 重试时不提交当前记录的位移。模拟器保持按采样轮次继续产生数据，已入队的帧保留。
- **V88 策略指纹唯一性 + 5 处双实例竞态收口（企业级加固批次）**：V88 `uk_strategy_eval_fingerprint(strategy_id, input_fingerprint)` 部分唯一索引 + `insertIdempotent(ON CONFLICT DO NOTHING)` 防双实例重复评估。`ChargeSettlementSnapshotIT` 实证 READ COMMITTED 的 EPQ 不重查 NOT EXISTS 子查询——等锁期间提交的新帧会让旧实现误结算（updated=1，有资损方向）；结算/告警恢复改为拿行锁后用独立连接新快照复查最近帧，看到新帧即跳过。outbox 发送前 `assertLeaseValid` 复验租约；模拟器帧带 `_src=sim` 避免 MQTT 回环自让位。收口机制由部署门禁第 9 节始终校验，防代码回退。

---

## 三、技术架构

### 3.1 后端：模块化单体

```
common（汇点模块）
 ├─ spi：TenantModuleProvider、VisibleSitesProvider     ← SPI 断环模式（system / site 各自实现）
 ├─ ModuleAccessRules：API → 模块 声明式规则表（含公共规则显式登记）
 ├─ TenantModuleInterceptor（模块门）+ ModuleCoverageValidator（未登记端点启动 fail-fast）
 └─ TenantContextHolder（tenantId / 可见站点 / 超管判定，每请求恢复）

业务模块（22 个顶层包）：system · site · device · iot · tariff · billing · revenue · alert · workorder · evcs · ocpp · vpp · enterprise · ai · carbon · dashboard · oneline · report · compute · demand · platform · common

守护：ArchUnit 模块间严格无环（`ModuleDependencyArchTest`：`slices().matching("com.energy.(*)..").should().beFreeOfCycles()`；冻结账本与 FreezingArchRule 已撤除，任何新增跨模块循环在单测阶段直接阻断）
- 模块间只允许单向依赖：`workorder → alert`（告警转单读 `alert_record`）；`alert` 经包内 `AlertPersistedEvent`（告警落库后、同事务内同步发布）通知 `workorder.AlertAutoWorkOrderListener` 建单，不再反向依赖。
- `enterprise` 是下层账务模块：`billing → enterprise`、`vpp → enterprise` 单向。`BusinessLedgerService` 只收纯值（站点/租户、来源类型与单号、业务日期、金额），不引用 bill/vpp 实体。
- 解环不使用 `@Lazy` / `ObjectProvider`。
（教训：site↔system 环曾被增量编译的陈旧 class 掩盖成假绿——架构敏感改动后跑 clean verify）
```

### 3.2 安全门四层（层层独立，缺一即拒）

| 层 | 机制 | 示例 |
|---|---|---|
| ① 认证 | Sa-Token 登录拦截 | 未登录 401 |
| ② 模块门 | TenantModuleInterceptor：anyOf 任一开通即过；**纯 admin 门（anyOf 恰为 admin）非超管 403**；admin\|asset 双归属不拦（客户自助） | 客户调 /api/system/users → 403 |
| ③ 角色注解 | @SaCheckRole 类级 / 方法级 | 激活码签发、开通、吊销仅 SUPER_ADMIN；/api/org/* 允许 admin 角色码 |
| ④ 服务层防线 | 租户分流 + scope/归属校验 + 防探测 404 + assertSiteVisible | 绑 PLATFORM 角色 403；动平台账号 403；改删不可见站点拒绝 |

### 3.3 菜单与前端

- **ModuleCatalog 单一注册表**：16 积木的 menuPaths / menuPrefixes / apiPatterns / tier 唯一来源；`/admin/ocpp` 已登记到 admin 模块；moduleOf 段边界匹配（/system 不吞 /system-foo）
- 菜单裁剪：`visibleMenuPaths = 租户模块天花板（过滤 expires_at）∩ 角色菜单 − 平台管理面前缀（/admin、/system、/wizard、/platform 非超管剔除）`
- `/admin/ocpp`（充电桩 OCPP）由 V93 补 C 节点并绑 `role_id=1`（SUPER_ADMIN）；V94 将该路径登记到 ModuleCatalog admin 模块，管理/命令 API 也显式 `@SaCheckRole("SUPER_ADMIN")`，页面可见、模块门与角色门收敛
- 双向防漂移测试：种子路径 → 注册表（ModuleCatalogTest / ModulePathRegistryTest）+ 规则引用模块码 → 注册表（referencedModules 反向断言）
- 前端（Vue3 + Element Plus）：
  - 路由守卫四查：token → modules → menuPaths → roles / superOnly
  - 场景切换器：顶层菜单组 = 场景（首页/工商储/光储充/虚拟电厂/组织管理/系统管理），localStorage 持久化（白名单校验）
  - 登录分流：redirect 参数 > admin 落 /platform > 首个可访问页
  - 按钮级积木显隐：转工单 / 签发激活码 / 开通积木按 modules / isSuperAdmin 控制

### 3.4 授权技术

```
激活码 = EMSL1.<base64url({tenantId, modules, expiry})>.<base64url(HMAC-SHA256 前 16 字节)>
```

- 验签先于解析；MessageDigest.isEqual 常量时间比较；码绑定租户（跨租户 403、旧格式 400 提示重签）
- secret：`energy.license.secret` ≥32 字符（不足启动 fail-fast）；未配置=启动随机 + 告警
- 激活/开通/吊销后 invalidate 进程内 60s TTL 缓存，立即生效
- 定位如实声明：**商业软保护（防误用 / 续费对账），非防破解安全边界**——私有化客户拿得到数据库

### 3.5 测试与质量

| 类别 | 规模 / 说明 |
|---|---|
| 单元测试 | 666 用例（合并验证 `mvn -B clean verify` 实跑；含 LicenseService 签发激活闭环 / 租户绑定 / 弱密钥拒收 / 反向防漂移） |
| 集成测试 | 418 用例，3 例跳过（KafkaTelemetryBrokerIT 2 例 + SimulatorCommandBrokerIT 1 例；Zonky 进程内真 PG + 本机 Redis；OrgAccessIT 越权防线、LicenseUpsertIT upsert 语义、ClientMenuScopeIT 双角色菜单、OutboxRelayIT） |
| 架构测试 | ArchUnit 模块间严格无环（`ModuleDependencyArchTest`，冻结账本已撤除） |
| 防漂移 | 菜单种子 ↔ 注册表 ↔ 规则表 三方双测 |
| E2E | 实跑 48 场景 / 7 spec 文件（页面健康巡检 + 登录/平台/告警/充电回归 + 新增 `/admin/ocpp` 菜单可达；spec 文件数≠场景数） |

关键质量教训：增量编译可能掩盖模块环与类漂移（假绿）——验收跑 `clean verify`；防漂移清单不许维护第二份手抄件。

### 3.6 持久层：Mapper XML 与 MyBatis-Plus 共存

- **规模**：58 个 Mapper 中 19 个含自定义 SQL（共 49 条语句：`<select>` 20 / `<update>` 17 / `<insert>` 11 / `<delete>` 1），其余约 39 个纯 `BaseMapper` 接口无需 XML。
- **配置**：`application.yml` 显式声明 `mybatis-plus.mapper-locations: classpath*:/mapper/**/*.xml`；全部自定义 SQL 只在 `backend/src/main/resources/mapper/<模块>/` 下维护，Mapper 接口的 SQL 注解已归零（避免重复 MappedStatement 导致启动失败）。
- **命名**：XML 文件名 = 接口简单名 + `.xml`，目录与 `com.energy.<模块>` 分包同构；`namespace` = 接口全限定名；语句 `id` = 接口方法名；方法签名与全部 `@Param` 不变。
- **职责边界**：`BaseMapper` 的通用方法由 MP 的 `SqlInjector` 运行时注入，XML **只写自定义方法**，id 不与通用方法同名；`@MapperScan("com.**.mapper")` 保持不变，XML 靠 namespace 绑定接口。
- **特殊写法**：`UPDATE … RETURNING`（outbox `claimBatch`）必须用 `<select resultType="java.util.Map" affectData="true" flushCache="true" useCache="false">` —— 其真正必要性：① `<update>` 语义返回影响行数 `int`，无法承载 `UPDATE … RETURNING` 的结果集；② `SqlCommandType.SELECT` 让租户拦截器走 `beforeQuery`，改成 `<update>` 会变成 `beforePrepare`，SQL 改写注入点变化。**认领写入的提交不由 `affectData` 决定**：`WorkOrderOutboxRelay.java:62` 用 `TransactionTemplate.execute(status -> outboxMapper.claimBatch(token))` 显式开启并提交事务，`affectData`（MyBatis 的 dirtySelect 标记）只关系该 `<select>` 的分派与结果集承载，并非「决定认领写入在 SqlSession 关闭时提交」的开关。该 XML 写法与迁移前注解版逐字等价、无害，仅需订正上述论证。`useGeneratedKeys` 的 `keyProperty="r.id"` / `"e.id"` 前缀保留。
- **租户隔离约定**：`TenantRowFilterInterceptor` 用 JSqlParser 改写 SQL，XML 中的 SQL 文本必须与迁移前注解逐字等价（别名、谓词顺序、PG 方言 `FOR UPDATE SKIP LOCKED` / `interval` / `power()` / `LEAST()` / `ON CONFLICT` 全部原样保留）；`<` / `<=` 等整段用 CDATA 包裹；`<select>` / `<update>` 元素类型与注解类型一致，保证注入点不变。

### 3.7 设备接入协议链路（V89~V94 增量，2026-11-28 更新）

四条链路共用 `device.decoder.TelemetryFrame` → `TelemetryService.report` 数据落地，以及 `V86` 重发帧幂等键 / `V87` 遥测丢弃日志；OCPP 走独立 WebSocket 长连接，**不实现** `ProtocolCodec` SPI（书面理由见 `docs/protocol/OCPP-INCREMENTAL-DESIGN.md:25`：长连接与「编解码短帧」模型不同）。以下按真实代码逐条列实现文件与已知边界。

**① OCPP 2.0.1 CSMS（独立接入）**
- 实现：`com.energy.ocpp`（42 类）；`OcppSchemaValidator` 从 `ocpp/schemas/2.0.1/*.json` 加载 128 个官方 schema；`OcppWebSocketEndpoint` 端点 `/ocpp/{cpId}`；`OcppHandshakeInterceptor` 由 `Sec-WebSocket-Protocol` 取 `ak_` 密钥 + 子协议 `ocpp2.0.1` 校验；`OcppDispatcher` 按 action 分派 12 入站 handler / 9 远程命令；`OcppBillingBridge` 计费桥接。落库 V91（四表）、V92（桥接列）、V93（菜单）、V94（防双计费唯一索引、补偿尝试数）。`OcppBillingCompensationJob` 重放 Ended 未入账事务，`OcppReceiptPurgeJob` 清理过期回执。
- 机制：握手先 setTenantId 再查库、每消息 restoreContext / finally clear；schema 未加载拒启动、未知 Action 拒、字段不合规抛 400（`OcppSchemaValidator.java:58-60,80-90`）；帧上限 `energy.ocpp.max-frame-bytes:65536`（`application.yml:88`）。
- 当前边界：帧上限按 UTF-8 字节数校验；schema 加载、非法字段、未知 action、计费失败清占位、补偿重放、过期回执清理均有自动化或 CI 覆盖。仍保留：出站 schema 校验未做、OCPP 真实桩联调未验收、`OcppSessionRegistry` 只持有本实例连接，多实例需连接亲和或外部路由；补偿达到 5 次后需人工处理。

**② SunSpec A/B 与华为 SUN2000 编解码**
- 实现：`iot/protocol/SunSpecCodec.java`、`SunSpecModelCatalog.java:19-21,53`、`HuaweiSun2000Codec.java:31,48,113`、`DeviceContext.java:11-24`、`V89__sunspec_point_map.sql`。
- 机制：按官方 `[ID][L]` 模型链自发现、未知模型按 L 跳过、`0xFFFF` End Model 终止（`SunSpecCodec.java:121-174`）；运行时 `sunssf` 动态 SF 换算、`SF ∉ [-10,10]` 拒绝（`:153-166`）；RTU 帧不含起始地址，必须由 topic 第四段 `frameStart` 携带，缺失即 fail-closed（`:103-107`）；产品→metric 映射优先 `SunSpecPointMapCache`、回落内置 `BUILTIN`。
- 已知边界：`SunSpecCodec.java:213-218` 显式拒绝下行 encode；model JSON 后端 / 模拟器逐字节双份、华为 12 点寄存器表 Java / Python 各一份，无跨语言一致性测试；极端 SF 值待补测。

**③ MQTT gzip/deflate 压缩 + 短码数组 + 字段裁剪**
- 实现：`iot/protocol/PayloadCompressionUtil.java`、`MqttJsonCodec.java:103-160`、`iot/mqtt/TelemetryInboundHandler.java:92-94,213`、`ThingPointMapFacade.java:20-24,78`、`V90`。
- 机制：topic 第五段 `gz/def` 或 magic byte（gzip `1f8b` / zlib `78xx`）识别编码（`PayloadCompressionUtil.java:76-98`）；两级硬上限 `mqtt.max-packet-bytes:65536`（压缩前）/ `mqtt.max-decompressed-bytes:262144`（解压后），流式到限即 413、解压失败 fail-closed（`application.yml:217-219`；`PayloadCompressionUtil.java:42-61`）；紧凑帧 `[[code,value,ts?],…]` 只传短码 / 值 / 时间，字段名被裁掉，云端按产品短码表还原 metric（`MqttJsonCodec.java:105-107,137-160`）。
- 已知边界：`PayloadCompressionUtil.java:93` zlib magic 仅认 4 种 FLG（0x01/0x5E/0x9C/0xDA）；畸形帧 / 未知 metricCode 丢弃（fail-closed）；上限在多段帧下的行为待实跑；短码服务不可用时紧凑上报 fail-closed、普通 JSON 帧不受影响（`MqttJsonCodec.java:40-48`）。

**④ 物模型版本化点位 / 模板继承 / 批量导入 / Facade**
- 实现：`V90__thing_model_versioned_points.sql`；`device/thingmodel/ThingModelService.java:27-28`（发布即快照、删除属性视为不兼容需 force）；`SunSpecPointMapService.java:62,87,105-106`（写当前生效版本 / 派生复制映射并重置 `version_no=1` / 发布同事务复制新版本快照）；`ThingRegisterMapMapper.xml` / `SunSpecPointMapMapper.xml` 取 `MAX(version_no)`；`ThingPointMapFacade.java:20-24,55,78,141`（短码→metric 统一门面、发布后失效缓存）；产品级 API + `frontend/src/views/admin/Products.vue` 一键导入。
- 机制：两套点位映射 `thing_register_map` / `sunspec_point_map` 加 `version_no`，唯一键升级为 `(product, version, 点位)`；`product_template` 加 `parent_id` / `source_version_no` 支持同类设备派生；短码取最新发布快照的 `property.code`，未定义 code 回退 metric。
- 已知边界：M-03 `MAX(version_no)` 并发发布可写同版本号、发布事务内 evict 缓存有旧映射回读窗口；模板继承与批量导入缺回归用例（复审报告 §4 ③）；两表在 `TenantRowFilterInterceptor.SHARED_CATALOG` 按平台共享目录不追加 tenant_id（架构弱点，R-03）。

---

## 四、一句话收束

**平台方卖积木、供模板、管全局；客户租户自有资产自助维护、本租户组织自己管、付费积木按授权期用——四层安全门保证"看到的不越权、能点的都合规"。**

---

## 附：当前遗留（backlog）

| 项 | 状态 |
|---|---|
| P2-2 密钥熵按字符数而非解码字节熵判定 | 保留 fail-fast 语义，v1 未上线可接受 |
| P3-1 codeForLegacy 留在 main（测试构造旧格式码用） | 已知 |
| P3-14 全链路 LocalDateTime 无时区（容器时区漂移敏感） | 项目既有口径 |
| 全局角色（PLATFORM）的可视化管理 UI | 平台侧现走 /system/roles 全视角，独立"平台角色管理页"待需求 |
