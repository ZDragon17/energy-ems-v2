# energy-ems-v2 Mapper XML 迁移与收尾增量设计

> 架构师：高见远（Gao） · 团队：software-xml-cleanup
> 状态：已实施。本文保留迁移设计与验收记录；当前 Flyway 基线为 V94。
> 范围：`backend` + `frontend` + `docs` + 仓库卫生；**不含任何业务源码功能变更**

---

## 0. 现状复核（先纠偏，再设计）

本设计在开始前逐一读取了真实文件，与主理人前期统计有 **两处必须纠正** 的差异：

| 项 | 前期统计 | 实测 | 说明 |
|---|---|---|---|
| 含自定义 SQL 的 Mapper | 约 20 个 | **19 个** | 逐个文件 word-boundary 统计确认 |
| 注解 SQL 总数 | 76（Select 20 / Update 17 / Insert 11 / Delete 28） | **49**（Select 20 / Update 17 / Insert 11 / Delete **1**） | `@Select/@Update/@Insert` 三项完全吻合；`@Delete` 的 27 条差额来自 Controller 里的 `@DeleteMapping`（Carbon 1、Billing 1、OcppAdmin 2、AlertRule 2、AlertChannel 1、Compute 1、CatalogDict 2、DeviceInstance 1、ProductTemplate 1、TariffScheme 5、VppSigning 1、DeviceAuth 1、Site 1、Report 1、OrgRole 1、OrgUser 1、SystemMenu 1、SystemUser 1、SystemRole 1），那是 Web 映射注解，**不属于 SQL，不参与迁移** |

其余前期结论均实测成立：

- `backend/pom.xml`：Spring Boot `4.1.3`、`mybatis-plus-spring-boot4-starter` `3.5.16`、`mybatis-plus-jsqlparser` `3.5.16`、`java.version=21`。
- `application.yml` 的 `mybatis-plus` 段只有 `configuration`（`map-underscore-to-camel-case: true`、`log-impl`）与 `global-config`，**确无 `mapper-locations`**。
- `EmsApplication` 有 `@MapperScan("com.**.mapper")`；部分接口另带 `@Mapper`（不影响 XML 绑定）。
- `MybatisPlusConfig` 注册了 `TenantRowFilterInterceptor extends TenantLineInnerInterceptor`（JSqlParser 改写 SQL，追加 `tenant_id = ?`）+ `PaginationInnerInterceptor`，顺序为租户在前、分页在后。
- `WorkOrderOutboxMapper` 8 条注解 SQL 为全仓最复杂（详见 §3.1）。
- `sys_menu` V20 只到 `/admin/products`（id 53）；`frontend/src/router/index.ts:163` 已注册 `path:'admin/ocpp'`；Flyway 现最大版本 **V92**。
- 残留实测：`13-logdiag-2/` **130M** 且自带 `.git`（68B gitfile）、`.orca-tmp/`（内含 `__pycache__`）、`scripts/__pycache__`、`simulators/sunspec/__pycache__`；根 `.gitignore` 未覆盖这三类。
- git 实测：`53 M + 53 ??`（较前期 `52 ??` 多 1，工作区在持续变动，执行时以现场为准），HEAD `e03ea20`。

---

## 1. XML 迁移策略

### 1.1 文件放置与命名

```
backend/src/main/resources/mapper/
├── workorder/WorkOrderOutboxMapper.xml
├── workorder/WorkOrderMapper.xml
├── ocpp/OcppTransactionMapper.xml
├── ocpp/OcppMessageReceiptMapper.xml
├── ocpp/OcppChargePointMapper.xml
├── ocpp/OcppConnectorMapper.xml
├── alert/AlertRecordMapper.xml
├── evcs/ChargeSessionMapper.xml
├── device/DeviceInstanceMapper.xml
├── device/thingmodel/ThingRegisterMapMapper.xml
├── device/thingmodel/SunSpecPointMapMapper.xml
├── system/TenantModuleMapper.xml
├── system/SysUserMapper.xml
├── system/SysRoleMapper.xml
├── billing/BillMonthlyMapper.xml
├── billing/BillPaymentMapper.xml
├── ai/strategy/StrategyEvaluationMapper.xml
├── vpp/VppSigningMapper.xml
└── tariff/TariffTouPeriodMapper.xml
```

- 目录 `<模块>` 与 `com.energy.<模块>` 包层级一致（允许 `device/thingmodel` 这类多段）。
- 文件名 = 接口简单名 + `.xml`（首字母大写，与接口严格同名）。
- `namespace` = **接口全限定名**（如 `com.energy.workorder.mapper.WorkOrderOutboxMapper`）。
- `<select|insert|update|delete id="...">` 的 `id` = **接口方法名**，一一对应，不改方法签名。

### 1.2 `mapper-locations` 配置

在 `application.yml` 的 `mybatis-plus` 根下显式加入：

```yaml
mybatis-plus:
  # 自定义 SQL 由 XML 承载；目录按 com.energy.<模块> 分包，与 Mapper 接口同构。
  # MP 3.5.16 默认已是 classpath*:/mapper/**/*.xml，此处显式声明以防版本升级静默失效。
  mapper-locations: classpath*:/mapper/**/*.xml
  configuration:
    map-underscore-to-camel-case: true
    log-impl: org.apache.ibatis.logging.slf4j.Slf4jImpl
  global-config:
    # ...保持原样
```

**与 MyBatis-Plus / BaseMapper 共存的注意事项（必须遵守）：**

1. 19 个目标接口全部 `extends BaseMapper<T>`（唯 `WorkOrderOutboxMapper` 是纯接口）。BaseMapper 的 17 个通用方法由 MP 的 `SqlInjector` 运行时注入 MappedStatement，**不走 XML**。XML 里**只写自定义方法**，且自定义 id 不得与 BaseMapper 注入方法同名（`insert`/`deleteById`/`updateById`/`selectById`/`selectList` 等）——本项目自定义方法名均带业务语义，无冲突。
2. `@MapperScan("com.**.mapper")` 已扫描全部 mapper 包；XML 靠 `namespace` 绑定接口，**无需**新增 `@Mapper` 或改扫描配置。
3. `mapper-locations` 是**全局**设置：配置后 MP 不再用默认路径，因此所有 XML 必须落在 `mapper/**` 下（本设计遵守）。
4. `map-underscore-to-camel-case: true` 只对**实体结果**生效；`resultType="map"` 时 Map 的 key 保持数据库列名原样（`id`、`order_id`…），与现有注解版返回一致，`OutboxRelayIT` 按列名取值不受影响。
5. `TenantRowFilterInterceptor` 按 `SqlCommandType` 分派：SELECT → `beforeQuery`，INSERT/UPDATE/DELETE → `beforePrepare`。**迁移时 `<select>` / `<update>` 等元素类型必须与注解类型一致**，否则租户条件注入点改变，行为会漂移（见 §2.3、§7 风险 3）。

### 1.3 迁移总原则：SQL 文本逐字等价

注解里的 SQL 文本（除 `#{}` 占位符外的关键字、函数名、类型转换、表别名、谓词顺序）**逐字搬进 XML**。原因：租户拦截器用 JSqlParser 对每条 SQL 做解析改写，当前注解 SQL 已被它解析且 IT 全绿；只要文本等价，改写行为就等价。**禁止**在本次迁移中"顺手优化"SQL（改别名、调谓词顺序、换 COALESCE 写法）。

---

## 2. 注解 → XML 语义等价对照表

### 2.1 注解与元素

| 注解 | XML 元素 | 要点 |
|---|---|---|
| `@Select("...")` 返回实体/List/标量 | `<select id="m" resultType="实体全限定名\|int\|java.math.BigDecimal">` | `resultType` 必须写全限定名或用内置别名（`map`、`int`、`long`）；返回 `List<T>` 时 `resultType` 写**元素类型** `T` |
| `@Select(affectData = true)` 返回 `List<Map>` | `<select id="m" resultType="java.util.Map" affectData="true" flushCache="true" useCache="false">` | **`affectData` 是合法的 XML `<select>` 属性**（MyBatis 3.5.16 DTD 支持），见 §2.3 |
| `@Update("...")` | `<update id="m">` | 返回影响行数 `int`，无需 `resultType` |
| `@Insert("...")` | `<insert id="m">` | 同上 |
| `@Delete("...")` | `<delete id="m">` | 同上 |
| `@SelectProvider/@UpdateProvider/...` | 对应 `<select>/<update>/...` + `<script>` 或动态标签 | 本项目 **0 条 Provider**，无需处理；若将来引入，用 `<if>/<where>/<set>/<foreach>` |
| `@Param("x")` | `#{x}` | 参数名必须逐字保留；多参时尤其重要 |
| `@Param("r") Entity r` | `#{r.field}` | 嵌套属性写法不变；`@Options(keyProperty="r.id")` 同样保留前缀 |

### 2.2 `@Options` 等价

| 注解写法 | XML 写法 | 出现位置 |
|---|---|---|
| `@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)` | `<select ... flushCache="true" useCache="false">` | `WorkOrderOutboxMapper.claimBatch` |
| `@Options(useGeneratedKeys = true, keyProperty = "e.id")` | `<insert id="insertIdempotent" useGeneratedKeys="true" keyProperty="e.id">` | `StrategyEvaluationMapper.insertIdempotent` |
| `@Options(useGeneratedKeys = true, keyProperty = "r.id", keyColumn = "id")` | `<insert ... useGeneratedKeys="true" keyProperty="r.id" keyColumn="id">` | `AlertRecordMapper.insertOnConflictSkip` |

> `useGeneratedKeys` 在 PG 上依赖 JDBC 返回生成列；注解版已验证可用，XML 版属性写入 `<insert>` 标签即可，行文完全一致。

### 2.3 ★ `UPDATE ... RETURNING` 与 `affectData`（最大技术风险点）

`WorkOrderOutboxMapper.claimBatch` 现有写法：

```java
@Select(value = """
        UPDATE work_order_event_outbox SET ... RETURNING id, order_id, ...
        """, affectData = true)
@Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
List<Map<String, Object>> claimBatch(@Param("token") UUID token);
```

**结论：必须用 `<select>`，不能用 `<update>`。** 三点说明（1、3 为 MyBatis 3.5.16 源码核实，2 为文档归因订正）：

1. `UPDATE ... RETURNING` 返回**结果集**，方法返回 `List<Map>`；`<update>` 的语义是返回影响行数 `int`，无法承载 RETURNING 的行。
2. `affectData` 是合法的 `<select>` 属性（MyBatis 的 dirtySelect 标记），保留它是为了不改变 `<select>` 的分派语义；但**认领写入的提交并不依赖它**——`WorkOrderOutboxRelay.java:62` 用 `TransactionTemplate.execute(status -> outboxMapper.claimBatch(token))` 显式开启并提交事务，`claimBatch` 的 UPDATE 落在该事务内、由 `execute` 返回时提交。因此 `<select affectData="true">` 的真正必要性是承载 `UPDATE … RETURNING` 的结果集并保持拦截器分派不变；把它说成「决定认领写入在 SqlSession 关闭时提交、漏写则中继整体失效」属于对事务边界的错误归因。该 XML 写法与注解版逐字等价、无害，仅需订正论证。
3. `SqlCommandType.SELECT` 决定租户拦截器走 `beforeQuery`；改成 `<update>` 会走 `beforePrepare`，租户 SQL 改写点变化。

XML 等价写法（`namespace` 略）：

```xml
<select id="claimBatch" resultType="java.util.Map"
        affectData="true" flushCache="true" useCache="false">
  <![CDATA[
  UPDATE work_order_event_outbox SET
      claimed_until = now() + interval '90 seconds',
      claim_token = #{token},
      publish_attempts = publish_attempts + 1
  WHERE id IN (
      SELECT id FROM work_order_event_outbox
      WHERE published_at IS NULL
        AND publish_state = 'pending'
        AND publish_attempts < 20
        AND (next_attempt_at IS NULL OR next_attempt_at <= now())
        AND (claimed_until IS NULL OR claimed_until <= now())
      ORDER BY id ASC
      LIMIT 8
      FOR UPDATE SKIP LOCKED
  )
  RETURNING id, order_id, tenant_id, site_id, action, payload, publish_attempts
  ]]>
</select>
```

- `#{token}` 置于 CDATA 内仍会被 MyBatis 正常解析（CDATA 只影响 XML 解析器，之后的 `XMLScriptBuilder` 仍对文本节点做 `#{}` 替换）。
- 验收：`OutboxRelayIT` 9/9 全绿，尤其 `claimMarksAttemptsAndLease`（RETURNING 有行）、`concurrentClaimsNeverDuplicate`（SKIP LOCKED 互斥）、`staleTokenWriteIsRejected`（CAS 写回生效 = 事务已提交）。

### 2.4 PG 方言与特殊字符

| 场景 | 处理 | 实例 |
|---|---|---|
| SQL 中的 `<` / `<=` | `<![CDATA[ ... ]]>` 整段包裹，或写成 `&lt;` / `&lt;=` | `publish_attempts < 20`、`create_time < now() - (#{days}::int * interval '1 day')`、`COALESCE(...) < #{endKwh}`、`next_attempt_at <= now()` |
| SQL 中的 `>` / `>=` | 同上，或 `&gt;` / `&gt;=`（XML 文本中 `>` 合法，但为统一建议转义） | `claimed_until > now()`、`t.value > 0`、`t.time >= now() - interval '2 minutes'` |
| `&` | `&amp;`（本项目 SQL 无 `&`） | — |
| PG 区间字面量 | **原样保留，不要改写** | `interval '90 seconds'`、`interval '60 seconds'`、`interval '1 minute'`、`interval '2 minutes'`、`INTERVAL '30 MINUTES'` |
| PG 函数 / 类型转换 | 原样保留 | `power(2, publish_attempts)`、`LEAST(...)`、`GREATEST(...)`、`#{days}::int`、`COALESCE`、`now()` |
| UPSERT / 行锁 | 原样保留 | `ON CONFLICT (...) DO NOTHING/UPDATE SET ... EXCLUDED.*`、`FOR UPDATE`、`FOR UPDATE SKIP LOCKED`、部分索引谓词 `ON CONFLICT (device_id) WHERE status = 'charging' DO NOTHING` |
| 动态 SQL | 本项目全部为**静态 SQL**，整段 CDATA 安全；若未来加 `<if>` 等标签，须把标签移到 CDATA 之外（CDATA 内标签会被当文本） | — |

---

## 3. 19 个 Mapper 逐文件迁移清单

> 相对路径均以 `backend/` 为根。注解数按 word-boundary 实测。SQL 文本一律逐字搬迁。

### 3.1 高风险组（T02）

| # | 接口与 XML 目标 | 注解数 | SQL 类型 | 特殊点 | 验收要点 |
|---|---|---|---|---|---|
| 1 | `src/main/java/com/energy/workorder/mapper/WorkOrderOutboxMapper.java` → `src/main/resources/mapper/workorder/WorkOrderOutboxMapper.xml` | **8** | 1 Insert / 1 Select / 6 Update | 纯接口（不 extends BaseMapper）；`claimBatch` = `UPDATE…RETURNING`+`SKIP LOCKED`+`affectData`+`@Options`；`interval '90 seconds'`/`'60 seconds'`/`'1 minute'`；`power()/LEAST()`；`insertOutbox` 的 `CASE WHEN #{markPublished}`；多个 `claim_token = #{token}` CAS | `<select affectData="true" flushCache="true" useCache="false" resultType="java.util.Map">`；`<`/`<=` 转义；`OutboxRelayIT` 9/9 |
| 2 | `src/main/java/com/energy/ocpp/mapper/OcppTransactionMapper.java` → `mapper/ocpp/OcppTransactionMapper.xml` | **6** | 1 Insert / 3 Update / 2 Select | `ON CONFLICT (tenant_id, charge_point_id, transaction_id) DO UPDATE`；`COALESCE(..., EXCLUDED.*)`；`selectForUpdate` 带 `FOR UPDATE` 返回实体；`selectStartKwh` 返回 `BigDecimal` | `resultType` 分别为实体全限定名 / `java.math.BigDecimal`；`OcppBillingBridgeIT`、`OcppDispatcherIT` 绿 |
| 3 | `src/main/java/com/energy/ocpp/mapper/OcppMessageReceiptMapper.java` → `mapper/ocpp/OcppMessageReceiptMapper.xml` | **4** | 1 Select / 1 Insert / 1 Update / **1 Delete** | **全仓唯一的 `@Delete`**：`create_time < now() - (#{days}::int * interval '1 day')`；`ON CONFLICT DO NOTHING`；`::int` cast | `<delete>` 中 `<` 转义；`#{days}` 绑定；回执保留天数 IT |
| 4 | `src/main/java/com/energy/ocpp/mapper/OcppChargePointMapper.java` → `mapper/ocpp/OcppChargePointMapper.xml` | **4** | 2 Insert / 2 Update | 两条 `ON CONFLICT (tenant_id, charge_point_id) DO UPDATE SET ... EXCLUDED.*`；`upsertBoot` 列多 | 两条 upsert 语义不互换；`OcppHandshakeIT` 绿 |
| 5 | `src/main/java/com/energy/ocpp/mapper/OcppConnectorMapper.java` → `mapper/ocpp/OcppConnectorMapper.xml` | **1** | 1 Insert | `ON CONFLICT (tenant_id, charge_point_id, connector_id) DO UPDATE` | 状态/错误码/当前事务 ID 覆盖正确 |

### 3.2 常规组（T03）

| # | 接口与 XML 目标 | 注解数 | SQL 类型 | 特殊点 | 验收要点 |
|---|---|---|---|---|---|
| 6 | `src/main/java/com/energy/alert/mapper/AlertRecordMapper.java` → `mapper/alert/AlertRecordMapper.xml` | **3** | 1 Select / 1 Insert / 1 Update | `@Options(useGeneratedKeys=true, keyProperty="r.id", keyColumn="id")` + `@Param("r")` 嵌套属性；`selectTimeoutActive` 有 `LEFT JOIN` + `NOT EXISTS` + `>= INTERVAL '30 MINUTES'` | id 回填非空（推送依赖）；超时恢复 CAS；相关 Alert IT |
| 7 | `src/main/java/com/energy/evcs/mapper/ChargeSessionMapper.java` → `mapper/evcs/ChargeSessionMapper.xml` | **3** | 1 Insert / 2 Update | 部分唯一索引 upsert `ON CONFLICT (device_id) WHERE status = 'charging' DO NOTHING`；`<`/`>` 各一处（`COALESCE(...) < #{endKwh}`、`t.value > 0`）；`interval '2 minutes'` | 结算原子 UPDATE 的 `NOT EXISTS` 语义不变；EVCS IT 绿 |
| 8 | `src/main/java/com/energy/device/thingmodel/mapper/ThingRegisterMapMapper.java` → `mapper/device/thingmodel/ThingRegisterMapMapper.xml` | **3** | 3 Select | 带 `@Mapper`；`COALESCE(MAX(version_no), 1)` 返回 `int`；`SELECT *` 返回 `List<实体>`；表在租户拦截器 `SHARED_CATALOG`（不追加 tenant_id） | `ThingModelIT` 3/3；`RegisterMapCache` 相关 UT |
| 9 | `src/main/java/com/energy/device/thingmodel/mapper/SunSpecPointMapMapper.java` → `mapper/device/thingmodel/SunSpecPointMapMapper.xml` | **3** | 3 Select | 同上，表 `sunspec_point_map`，同为共享目录 | 同上 |
| 10 | `src/main/java/com/energy/system/mapper/TenantModuleMapper.java` → `mapper/system/TenantModuleMapper.xml` | **3** | 2 Insert / 1 Select | 两条 `ON CONFLICT (tenant_id, module_code) DO UPDATE`：`upsertGrant` 用 `CASE WHEN ... IS NULL THEN NULL ELSE GREATEST(...)` 保留永久授权；`upsertGrantRaw` 覆写 | 两条 upsert **不可互换**；`LicenseUpsertIT` 绿 |
| 11 | `src/main/java/com/energy/device/mapper/DeviceInstanceMapper.java` → `mapper/device/DeviceInstanceMapper.xml` | **2** | 1 Select / 1 Update | `selectSiteIdIncludingDeleted` 含逻辑删除（仍走租户行过滤）；心跳刷新带 `deleted = 0` | 鉴权读历史语义不变 |
| 12 | `src/main/java/com/energy/billing/mapper/BillMonthlyMapper.java` → `mapper/billing/BillMonthlyMapper.xml` | **2** | 1 Select / 1 Update | `SELECT * ... FOR UPDATE` 行锁；CAS `status = #{to} WHERE ... status = #{from}`（表无 update_time） | 并发最后一笔置 paid 的 IT |
| 13 | `src/main/java/com/energy/ai/strategy/mapper/StrategyEvaluationMapper.java` → `mapper/ai/strategy/StrategyEvaluationMapper.xml` | **1** | 1 Insert | `@Options(useGeneratedKeys=true, keyProperty="e.id")`（**无 keyColumn**）；部分唯一 `ON CONFLICT (strategy_id, input_fingerprint) WHERE input_fingerprint IS NOT NULL DO NOTHING` | 指纹去重 IT；id 回填 |
| 14 | `src/main/java/com/energy/workorder/mapper/WorkOrderMapper.java` → `mapper/workorder/WorkOrderMapper.xml` | **1** | 1 Select | `SELECT * FROM work_order WHERE id = #{id} FOR UPDATE` | 流转前置证据锁 IT |
| 15 | `src/main/java/com/energy/vpp/mapper/VppSigningMapper.java` → `mapper/vpp/VppSigningMapper.xml` | **1** | 1 Select | `SELECT * FROM vpp_signing WHERE id = #{id} FOR UPDATE` | 结算/补录串行化 IT |
| 16 | `src/main/java/com/energy/tariff/mapper/TariffTouPeriodMapper.java` → `mapper/tariff/TariffTouPeriodMapper.xml` | **1** | 1 Select | `SELECT id FROM tariff_scheme WHERE id = #{schemeId} FOR UPDATE` 返回 `int` | 并发重叠守卫 IT |
| 17 | `src/main/java/com/energy/billing/mapper/BillPaymentMapper.java` → `mapper/billing/BillPaymentMapper.xml` | **1** | 1 Select | `SELECT COALESCE(SUM(amount), 0) ...` 返回 `BigDecimal` | 收款合计 IT |
| 18 | `src/main/java/com/energy/system/mapper/SysUserMapper.java` → `mapper/system/SysUserMapper.xml` | **1** | 1 Select | **方法无 `@Param`**：`selectTenantAdminIds(Long tenantId)`，注解里用 `#{tenantId}` | 见 §4.3：建议补 `@Param("tenantId")`；`ClientMenuScopeIT` 绿 |
| 19 | `src/main/java/com/energy/system/mapper/SysRoleMapper.java` → `mapper/system/SysRoleMapper.xml` | **1** | 1 Select | **方法无 `@Param`**：`selectRoleCodesByUserId(Long userId)`，注解里用 `#{userId}` | 同上，建议补 `@Param("userId")` |

---

## 4. 是否删除注解：决策与理由

### 4.1 决策：已迁移的注解**必须删除**，只保留 XML 单一来源

理由（第 1 条是硬性正确性要求）：

1. **重复 MappedStatement 会导致启动失败。** MyBatis 加载顺序为：先解析 `mapper-locations` 的 XML，再由 `@MapperScan` 解析接口注解。XML 与注解若同时定义 `namespace.id`，`Configuration.StrictMap.put()` 检测到重复 key 会抛 `IllegalArgumentException: Mapped Statements collection already contains key ...`。**不删注解 = 应用起不来**。
2. **避免双源漂移。** 同一条 SQL 存两份，日后改一处必漏另一处，行为取决于加载顺序，不可维护。
3. **符合用户明确诉求**（"不要都用注解在 mapper 层操作"）——XML 成为自定义 SQL 的唯一权威载体。

### 4.2 删除范围与编译影响

- 删除：`@Select`、`@Update`、`@Insert`、`@Delete` 及其 `@Options`（含 `value = """..."""` 文本）。
- **保留**：方法签名、返回类型、全部 `@Param`、`@Mapper`（若有）、`extends BaseMapper<T>`、类 Javadoc。
- 清理因删注解而不再使用的 `import`（如某接口删空后只剩 `@Param` 与 `BaseMapper` 的 import）；Java 对未使用 import 不报错，但应清干净。
- 对调用方**零影响**：方法签名未变，无需改任何 Service/Controller；不影响二进制兼容。
- 编译验证：`cd backend && /d/Soft/apache-maven-3.9.5/bin/mvn -o -DskipTests compile`。

### 4.3 两处无 `@Param` 方法的处理（需主理人拍板）

`SysUserMapper.selectTenantAdminIds(Long tenantId)` 与 `SysRoleMapper.selectRoleCodesByUserId(Long userId)` 未标 `@Param`，注解 SQL 用 `#{tenantId}` / `#{userId}` 能工作，是因 Spring Boot 编译插件默认开启 `-parameters`。XML 迁移有两种做法：

- **推荐**：迁移时给这两个方法补 `@Param("tenantId")` / `@Param("userId")`，XML 继续写 `#{tenantId}` / `#{userId}`。仅加注解、不改签名类型，调用方无感，参数绑定不依赖编译器开关。
- 备选：XML 里改写成 `#{arg0}` 或 `#{param1}`，可读性差且与现有风格不一致。

> 此项已列入 §10 待明确事项，需主理人确认后再由工程师执行。

---

## 5. 残留清理与 git 提交计划

### 5.1 待删 / 待移路径清单（确切）

| 路径 | 处置建议 | 理由 / 注意 |
|---|---|---|
| `13-logdiag-2/`（130M，自带 68B `.git` gitfile） | **移出仓库**至备份位置，如 `D:/orca-backups/energy-ems-v2/13-logdiag-2/`，移出后确认 `git status` 不再显示 | 目录内嵌 `.git`，`git rm -r` 可能触发嵌套仓库/子模块语义异常；直接 `rm -rf` 属 **destructive**，且内含历史快照，**必须由主理人向用户确认后执行**。备份位置也需用户确认 |
| `.orca-tmp/`（含 `__pycache__`） | 加入 `.gitignore`（`.orca-tmp/`）；目录本身可保留或删除 | 工具临时产物；删除需确认 |
| `scripts/__pycache__/` | 加入 `.gitignore`（`__pycache__/`、`*.pyc`）；可删 | Python 缓存 |
| `simulators/sunspec/__pycache__/` | 同上 | Python 缓存 |
| `.orca-tmp/__pycache__/` | 随 `.orca-tmp/` 一起忽略 | Python 缓存 |

`.gitignore` 追加块（建议放在文件末尾）：

```gitignore
# 工具会话临时目录 / Python 缓存（不入库）
.orca-tmp/
__pycache__/
*.pyc
# 历史日志诊断快照（130M，含内嵌 .git；移出仓库后仍保留忽略以防回流）
13-logdiag-2/
```

**红线（写给工程师）：**

- **不得自行执行 destructive 操作**（删 `13-logdiag-2/`、删 `__pycache__`、任何 `rm -rf`）。先出清单交主理人，由主理人向用户确认后再执行。
- **不得自行 `git commit` / `git push`**。所有提交由主理人确认清单后执行。
- 工作区现有 `53 M + 53 ??` 多为在途改动，`git add` 必须**按明确路径**添加，严禁 `git add -A` / `git add .`。

### 5.2 分批提交建议（4 批，按主理人指定）

| 批次 | 内容 | 对应任务 |
|---|---|---|
| 批 1：XML 批 | 19 个 XML + 19 个接口删注解/补 @Param + `application.yml` 的 `mapper-locations` | T01 / T02 / T03 |
| 批 2：菜单 + E2E 批 | `V93__ocpp_menu_seed.sql` + `page-health.spec.ts` + `ocpp.spec.ts` | T04 |
| 批 3：文档批 | `README.md`、`docs/architecture/ARCHITECTURE-OVERVIEW.md`、`docs/protocol/protocol-spi.md`、文档索引 | T05 |
| 批 4：特性代码批 / 仓库卫生批 | 在途业务改动、`.gitignore`、清理结果（含 `13-logdiag-2/` 移出）——**须用户确认后**单独成批 | T01（清理部分）/ 主理人统筹 |

> 批 1 与批 2 无相互依赖，可先后提交；批 3 依赖前两批的实测数字；批 4 独立但若改动 README/文档需与批 3 协调避免冲突。

---

## 6. OCPP sys_menu + 前端 E2E 方案

### 6.1 迁移文件

- 路径：`backend/src/main/resources/db/migration/V93__ocpp_menu_seed.sql`（V92 为当前最大版本，V93 顺延）。
- 命名风格对标 `V20__menu_seed.sql` / `V66__catalog_dict_menu.sql`（后者是最近一次"路由已有、菜单缺失"的同类修复，最佳模板）。

### 6.2 字段与现有对标

V66 用 `(name, type, parent_id, path, component, perm, icon, sort)`、不写死 id（靠 `BIGSERIAL`）、sort 接在 13/14 之后。V93 依样：

```sql
-- V93: OCPP 充电桩管理页菜单（前端路由 admin/ocpp 已注册，sys_menu 缺 C 节点）
-- 背景：路由守卫 canAccess() 在 menuPathsReady 后要求 routePath ∈ menuPaths；
--       sys_menu 无 /admin/ocpp → 登录后菜单树与 menuPaths 均不含该路径 → 页面被裁掉。
-- 对标：V20 系统管理（parent_id=5）、V66 同类补菜单（不写死 id + 绑 SUPER_ADMIN）。

INSERT INTO sys_menu (name, type, parent_id, path, component, perm, icon, sort)
SELECT '充电桩(OCPP)', 'C', 5, '/admin/ocpp', NULL, NULL, 'ChargingStation', 15
WHERE NOT EXISTS (
  SELECT 1 FROM sys_menu WHERE path = '/admin/ocpp' AND type = 'C'
);

-- SUPER_ADMIN（role_id=1）绑定，与 V20/V66 同口径；租户 admin 由「角色管理→分配菜单」自行分配。
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m
WHERE m.path = '/admin/ocpp' AND m.type = 'C'
ON CONFLICT DO NOTHING;

-- 回滚：
-- DELETE FROM sys_role_menu WHERE menu_id IN (SELECT id FROM sys_menu WHERE path='/admin/ocpp');
-- DELETE FROM sys_menu WHERE path='/admin/ocpp' AND type='C';
```

- `name` 用 `'充电桩(OCPP)'`（与 `router/index.ts:166` 的 `meta.title` 完全一致，E2E 断言稳定）。
- `parent_id=5` 挂"系统管理"；`sort=15` 接 V66 的 13/14 之后。
- `sys_menu.path` **无唯一索引**，故用 `WHERE NOT EXISTS` 做幂等守卫（比 V66 的直接 INSERT 更稳）。
- 仅绑 `role_id=1`：E2E 用 SUPER_ADMIN 登录可覆盖；租户 admin 的可见性走既有"分配菜单"流程，不额外写死。

### 6.3 E2E 落点

1. **改** `frontend/e2e/page-health.spec.ts`：在 `ROUTES` 数组加一条 `['/admin/ocpp', '充电桩(OCPP)']`。这条通用巡检会校验页面非白屏、无 console error、无 4xx——直接证明菜单裁剪放行且页面可达。
2. **新增** `frontend/e2e/ocpp.spec.ts`（可选但推荐），专测"菜单可见且可点达"：

```ts
import { test, expect } from '@playwright/test'
import { login } from './helpers'

test.describe('OCPP 管理页菜单可达', () => {
  test('侧栏菜单可见且点击后落在 /admin/ocpp', async ({ page }) => {
    await login(page)                                   // SUPER_ADMIN → /platform
    const menu = page.getByText(/充电桩\(OCPP\)|充电桩（OCPP/, { exact: false }).first()
    await expect(menu).toBeVisible()                    // 菜单树含该节点
    await menu.click()
    await page.waitForURL('**/admin/ocpp', { timeout: 10_000 })
    await expect(page.getByText(/充电桩（OCPP 2\.0\.1）/)).toBeVisible()  // PageContainer 标题
  })
})
```

> 注意全角/半角括号差异：路由 `meta.title` 用半角 `(OCPP)`，`OcppChargers.vue` 页标题用全角 `（OCPP 2.0.1）`，断言用正则兼容。

3. 运行：需 `.env` 的 `E2E_ADMIN_PASSWORD`；`cd frontend && npx playwright test`。

---

## 7. 文档订正清单

> **数字口径订正（2026-11-26，权威以 `mvn -o verify` 实跑为准）**：下表「订正为」列凡涉及 UT / IT 数字，统一为 **568 UT / 92 套件 + 363 IT / 88 套件**。`620 / 101` 是把 `surefire-reports` 下 9 个历史残留 `*IT.txt`（`DemandSaveBaselineIT(4)`、`MqttCompactInboundIT(1)`、`SunSpecSpiIT(2)`、`TelemetryIngestIntegrityIT(2)`、`ThingModelIT(3)`、`ThingModelVersioningIT(5)`、`OcppBillingBridgeIT(5)`、`OcppDispatcherIT(18)`、`OcppHandshakeIT(12)`，合计 52 例）重复计入 UT 聚合的错误口径（`568+52=620`、`92+9=101`），**不得再当权威数字**；更早的 486/318 等数值无对应来源，不予采信。E2E 统一为 **48 场景 / 7 spec 文件**（`page-health.spec.ts` 的 ROUTES 循环展开贡献 41 场景），spec 文件数 ≠ 场景数。

| 文件 | 位置 | 现状 | 订正为 |
|---|---|---|---|
| `README.md` | `:96` | `Flyway 至 V89（… / V89 SunSpec 点位映射）` | `Flyway 至 V93（… / V89 SunSpec 点位映射 / V90 物模型版本化点位 / V91–V92 OCPP CSMS / V93 OCPP 菜单）`，保留 V76 空号说明 |
| `README.md` | `:97` | `86+ UT 类/530+ 例 + 80+ IT 类` | `92 UT 套件/568 例 + 88 IT 套件/363 例（Zonky 内嵌 PG；verify 实跑）` |
| `README.md` | `:170` | `Flyway 自动执行 V1→V89` | `Flyway 自动执行 V1→V93` |
| `README.md` | `:239` | `486 用例 / 86 类` | `568 用例 / 92 套件（verify 实跑）` |
| `README.md` | `:240` | `318 用例 / 80 类（含上述 broker 用例）` | `363 用例 / 88 套件（含上述 broker 用例）` |
| `README.md` | `:241–242` | 前端单测 65 用例 / e2e 46 场景 | **不要直接改成 13**：`13 spec（7 单测 + 6 E2E）` 是**文件数**，65/46 是**用例数**，口径不同。E2E 以 `npx playwright test --list` 实跑为准：**48 场景 / 7 spec 文件**（`ocpp` 1 / `page-health` 41 / `platform` 2 / `login` 1 / `dashboard` 1 / `alert` 1 / `evcs` 1；`page-health` 由 ROUTES 循环展开）；前端单测由 `npm test` 实跑取真实用例数再更新（见 §10） |
| `README.md` | `:247–259`（深入文档表） | 缺 OCPP / 本次迁移设计 | 补两行：`docs/protocol/OCPP-INCREMENTAL-DESIGN.md`（OCPP 2.0.1 CSMS 增量设计）、`docs/architecture/MAPPER-XML-MIGRATION-DESIGN.md`（自定义 SQL 的 XML 迁移约定）；可选补根 `QUALITY-GATES.md` |
| `README.md` | `:106` | `docs/ # 架构说明/协议 SPI/运维手册/handbook.html` | 加一句"含持久层 XML 迁移约定与 OCPP 增量设计" |
| `docs/architecture/ARCHITECTURE-OVERVIEW.md` | 新增 `3.6` 节（放在 `3.5 测试与质量` 后） | 无持久层章节 | 增补「3.6 持久层：Mapper XML 与 MyBatis-Plus 共存」：58 个 Mapper / 19 个含自定义 SQL（49 条）现由 `resources/mapper/**` 承载；`mapper-locations` 约定；namespace/id 命名；BaseMapper 通用方法由 MP 注入、XML 只放自定义方法；`UPDATE…RETURNING` 用 `<select affectData="true">`；租户拦截器要求 SQL 文本逐字等价 |
| `docs/architecture/ARCHITECTURE-OVERVIEW.md` | `:142–143` | UT 267 / IT 92 | 568 UT / 92 套件 + 363 IT / 88 套件（verify 实跑） |
| `docs/architecture/ARCHITECTURE-OVERVIEW.md` | `:146` | `E2E 6（…充电桩）` | 48 场景 / 7 spec 文件（`page-health` 循环展开），并注明新增 `/admin/ocpp` 菜单可达巡检 |
| `docs/architecture/ARCHITECTURE-OVERVIEW.md` | `3.3 菜单与前端` | 未提 OCPP 菜单 | 补一句：`/admin/ocpp`（充电桩 OCPP）由 V93 补 C 节点并绑 SUPER_ADMIN |
| `docs/protocol/protocol-spi.md` | `:3–4` 状态行 | `M2.1 + M2.2 已实施…DeviceSessionManager/DeviceShadow/OTA 属 M2 后续批次` | 补充现状：V90 双映射版本化、V91/V92 OCPP 2.0.1 CSMS 已落地（独立 WebSocket 接入，非 `ProtocolCodec SPI`） |
| `docs/protocol/protocol-spi.md` | `:142` | `ThingPointMapFacade … 供 MQTT 紧凑上报与后续 OCPP 复用` | 改为准确表述：`供 MQTT 紧凑上报；OCPP 2.0.1 CSMS 走独立 WebSocket 接入（V91/V92），目前不复用该 facade` |
| 文档索引 | README 深入文档表 | 见上 | 本设计与 OCPP 增量设计入库后，索引同步补齐 |

---

## 8. 有序任务列表（最重要）

> 5 个任务，按依赖排序；路径相对仓库根。T01 为基础设施批次，T02/T03 可并行，T04 独立，T05 收尾。

### T01 — 持久层配置基线、试迁移与清理清单（P0）

- **源文件**：`backend/src/main/resources/application.yml`（加 `mapper-locations`）、`.gitignore`（加忽略块）、`backend/src/main/resources/mapper/`（新建目录骨架）；**试迁 5 个简单 Mapper**：
  - `backend/src/main/java/com/energy/workorder/mapper/WorkOrderMapper.java` → `backend/src/main/resources/mapper/workorder/WorkOrderMapper.xml`
  - `backend/src/main/java/com/energy/vpp/mapper/VppSigningMapper.java` → `backend/src/main/resources/mapper/vpp/VppSigningMapper.xml`
  - `backend/src/main/java/com/energy/tariff/mapper/TariffTouPeriodMapper.java` → `backend/src/main/resources/mapper/tariff/TariffTouPeriodMapper.xml`
  - `backend/src/main/java/com/energy/billing/mapper/BillMonthlyMapper.java` → `backend/src/main/resources/mapper/billing/BillMonthlyMapper.xml`
  - `backend/src/main/java/com/energy/billing/mapper/BillPaymentMapper.java` → `backend/src/main/resources/mapper/billing/BillPaymentMapper.xml`
  - 5 个接口同步删注解；
- **依赖**：无
- **验收**：
  1. `/d/Soft/apache-maven-3.9.5/bin/mvn -o -DskipTests compile` 通过（在 `backend/` 下执行）；
  2. 应用能启动、无 `Mapped Statements collection already contains key`；
  3. 上述 5 个 Mapper 的相关 IT 全绿（尤其两个 `FOR UPDATE` 行锁、CAS 状态迁移、SUM 返回 BigDecimal）；
  4. 产出残留清理**清单**（不执行 destructive 操作），交主理人确认。

### T02 — 高风险 Mapper XML 迁移（P0）

- **源文件**：`mapper/workorder/WorkOrderOutboxMapper.xml`、`mapper/ocpp/OcppTransactionMapper.xml`、`mapper/ocpp/OcppMessageReceiptMapper.xml`、`mapper/ocpp/OcppChargePointMapper.xml`、`mapper/ocpp/OcppConnectorMapper.xml`，及对应 5 个 `src/main/java/.../mapper/XxxMapper.java` 删注解。
- **依赖**：T01（沿用目录、配置、命名约定）
- **验收**：
  1. `WorkOrderOutboxMapper.xml` 的 `claimBatch` 严格用 `<select resultType="java.util.Map" affectData="true" flushCache="true" useCache="false">`，SQL 文本逐字等价；
  2. `OutboxRelayIT` **9/9** 绿；
  3. OCPP 相关 IT（`OcppHandshakeIT`、`OcppDispatcherIT`、`OcppBillingBridgeIT`）全绿；
  4. 全仓 `@Delete` 注解从 Mapper 层清零（唯一那条进 XML）。

### T03 — 其余 9 个 Mapper XML 迁移（P0）

- **源文件**：`mapper/alert/AlertRecordMapper.xml`、`mapper/evcs/ChargeSessionMapper.xml`、`mapper/device/DeviceInstanceMapper.xml`、`mapper/device/thingmodel/ThingRegisterMapMapper.xml`、`mapper/device/thingmodel/SunSpecPointMapMapper.xml`、`mapper/system/TenantModuleMapper.xml`、`mapper/system/SysUserMapper.xml`、`mapper/system/SysRoleMapper.xml`、`mapper/ai/strategy/StrategyEvaluationMapper.xml`，及对应 9 个接口删注解（含 2 处 `@Param` 补齐，待 §10 确认）。
- **依赖**：T01（可与 T02 并行）
- **验收**：
  1. `AlertRecordMapper` / `StrategyEvaluationMapper` 的 `useGeneratedKeys` id 回填非空；
  2. `TenantModuleMapper` 两条 upsert 语义（GREATEST 保留 vs 覆写）不互换，`LicenseUpsertIT` 绿；
  3. `ThingModelIT` 3/3、`ClientMenuScopeIT` 绿；
  4. 全仓 Mapper 层 SQL 注解数归零：`@Select 0 / @Update 0 / @Insert 0 / @Delete 0`，XML 共 19 个、自定义语句共 **49** 条。

### T04 — OCPP sys_menu 种子与前端 E2E（P1）

- **源文件**：`backend/src/main/resources/db/migration/V93__ocpp_menu_seed.sql`（新增）、`frontend/e2e/page-health.spec.ts`（ROUTES 加 `/admin/ocpp`）、`frontend/e2e/ocpp.spec.ts`（新增）。
- **依赖**：无（与 T01–T03 独立；仅需后端含 V93  migrate 后运行 E2E）
- **验收**：
  1. Flyway 升至 V93，`sys_menu` 含 `('/admin/ocpp','C',parent=5)`，`sys_role_menu` 有 `role_id=1` 绑定；
  2. 重复执行迁移脚本幂等（WHERE NOT EXISTS 守卫生效）；
  3. `npx playwright test` 全绿，`/admin/ocpp` 菜单可见且点击可达，无 console error / 4xx。

### T05 — 文档订正、全量验收与提交清单（P1）

- **源文件**：`README.md`、`docs/architecture/ARCHITECTURE-OVERVIEW.md`、`docs/protocol/protocol-spi.md`（含 README 文档索引）；产出提交清单交主理人。
- **依赖**：T01、T02、T03、T04
- **验收**：
  1. 文档数字与门禁实测一致，§7 清单逐条落实；
  2. `cd backend && /d/Soft/apache-maven-3.9.5/bin/mvn -o clean verify`：UT 568 / 92 套件 + IT 363 / 88 套件（verify 实跑）全绿；部署门禁 29/29、容量门禁 7/7 不退化；
  3. 前端 `npm test` + `npx playwright test` 绿；
  4. 产出 §5.2 的 4 批提交清单（**不自行 commit/push**）。

### 任务依赖图

```mermaid
graph LR
  T01[T01 配置基线+5 个试迁+清理清单] --> T02[T02 高风险 5 Mapper XML]
  T01 --> T03[T03 其余 9 Mapper XML]
  T04[T04 OCPP 菜单+E2E] --> T05
  T02 --> T05[T05 文档订正+全量验收+提交清单]
  T03 --> T05
```

---

## 9. 共享约定（写给工程师）

- **XML 命名**：文件名 = 接口简单名 + `.xml`；目录按 `com.energy.<模块>` 同构；`namespace` = 接口全限定名；`id` = 方法名。
- **缩进/格式**：XML 用 2 空格缩进；SQL 体每段 4 空格对齐，关键字大写，一行一子句；整段静态 SQL 用 `<![CDATA[ ... ]]>` 包裹。
- **SQL 风格**：**逐字搬迁**，不改别名/谓词顺序/函数写法；`#{}` 占位符原样保留；`#{}` 与 `#{r.xxx}` 嵌套写法不变。
- **动态标签**：本次全是静态 SQL；若确需 `<if>`，标签必须置于 CDATA 之外。
- **注解删除**：迁一条删一条的注解与 `@Options`，保留方法签名与全部 `@Param`；清理未用 import。
- **参数绑定**：多参用 `@Param` 名引用；无 `@Param` 的两处按 §4.3 决策处理。
- **测试对比方法**：
  1. 迁移前后对同一 Mapper 跑其关联 IT，断言集不变；
  2. 用 `log-impl: Slf4jImpl` 的 SQL 日志比对迁移前后**实际执行 SQL**（含租户拦截注入的 `tenant_id` 条件）是否一致；
  3. 重点盯 `UPDATE…RETURNING` 的返回值、`useGeneratedKeys` 回填、行锁并发用例。
- **命令口径**：仓库根无聚合 pom，`backend` 自身是 Maven 根；Maven 不在 PATH，统一用 `cd backend && /d/Soft/apache-maven-3.9.5/bin/mvn -o <goals>`。

---

## 10. 风险与回滚

| 风险 | 触发 | 缓解 |
|---|---|---|
| **R1 XML 写错致 IT 全挂** | SQL 文本改写、CDATA 漏转义、resultType 写错 | 逐字搬迁 + `<![CDATA]>`；迁移前后 SQL 日志比对；按 Mapper 分批验证，不一次性全切 |
| **R2 启动即失败（重复 MappedStatement）** | 注解未删干净 | 按 §4 迁一条删一条；启动冒烟 + `compile` 前置；错误特征 `Mapped Statements collection already contains key` |
| **R3 outbox 认领结果集 / 分派漂移** | `claimBatch` 误用 `<update>`（无法承载 RETURNING 结果集、租户拦截分派由 `beforeQuery` 变 `beforePrepare`）；认领写入的提交由 `WorkOrderOutboxRelay.java:62` 的 `TransactionTemplate` 保证，与 `affectData` 无关（见 §2.3 订正） | §2.3 固定写法；`OutboxRelayIT` 的 CAS / RETURNING 用例直接暴露 |
| **R4 租户隔离行为漂移** | SQL 文本变化导致 JSqlParser 改写点不同 | 文本逐字等价；`<select>`/`<update>` 元素类型与注解一致；相关隔离 IT 全绿 |
| **R5 `useGeneratedKeys` 不回填** | `keyProperty` 前缀丢失（`r.id`/`e.id`） | 保留 `@Param` 前缀写法；IT 断言 id 非空 |
| **R6 误提交在途改动 / destructive 误操作** | `git add -A`、直接 `rm -rf 13-logdiag-2/` | 按明确路径 add；destructive 与 commit 均需主理人（及用户）确认；工程师只出清单 |
| **R7 前端测试数字口径错配** | 把 13 spec（文件数）当用例数写进 README | §7 已标注；以实跑用例数为准 |

**回滚路径（git 层面）：**

- 每批独立提交（§5.2），出问题用 `git revert <批次 commit>` 逐批回滚，Granularity 到批；
- 回滚后 XML 消失、注解版随 revert 恢复，应用回到注解 SQL 状态，服务不受影响（注解版是当前生产实现，可安全回退）；
- `V93` 菜单若需回滚，执行迁移文件注释中的两条 `DELETE`（Flyway 已执行记录保留，不重复执行）；
- 因无聚合 pom，回滚仅影响 `backend/`；前端 E2E 与文档批各自独立，可单独 revert；
- 回滚后重跑 `mvn -o clean verify` 与前端测试确认基线恢复。

---

## 11. Anything UNCLEAR（待主理人确认事项）

1. **数字口径**：前端 `13 spec（7 单测 + 6 E2E）` 是**文件数**，README 的 `65/46` 是**用例数**；README 更新需工程师实跑取真实用例数，不能直接套 13。（T05）
2. **无 `@Param` 两方法**：是否接受给 `SysUserMapper` / `SysRoleMapper` 补 `@Param`（推荐补，见 §4.3）？涉及 mapper 接口源码微调，需拍板。（T03）
3. **`13-logdiag-2/` 备份位置**：移出仓库的目标路径（建议 `D:/orca-backups/energy-ems-v2/13-logdiag-2/`）及是否允许移动，需向用户确认；工程师不得自行删除。（T01）
4. **git 提交执行人**：本设计要求工程师只出清单，**不自行 commit/push**；确认提交由主理人统一执行。（全部任务）
5. **菜单 name 文案**：`/admin/ocpp` 取 `'充电桩(OCPP)'`（与路由 meta.title 一致） vs `'充电桩监控'`（与其他 C 节点命名风格一致）；推荐前者，E2E 断言稳定。（T04）
6. **V93 幂等守卫**：`sys_menu.path` 无唯一索引，采用 `WHERE NOT EXISTS`（推荐）而非 V66 的直接 INSERT；确认是否接受与既有 seed 风格略有差异。（T04）
7. **快照内重复 Mapper**：`13-logdiag-2/` 里也有一份 `WorkOrderOutboxMapper.java`/`ChargeSessionMapper.java`，本设计**不迁移**它们（快照整体移出仓库）；确认无遗漏需求。
