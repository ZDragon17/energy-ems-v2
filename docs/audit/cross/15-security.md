# 15 安全专项（横切复检）

> 核查日期：2026-11-06。只读审计；证据全部实读（文件行号可复现）。
> 方法：静态代码走查（grep/逐文件实读）+ 依赖清单比对（pom.xml、package-lock.json）+ 公开 CVE 库检索（NVD/阿里云漏洞库/Snyk）。未运行任何构建/测试/服务（合同禁止）。

## 核查范围与方法

- 范围：`backend/src/main/java/**`、`backend/src/main/resources/**`（含 `db/migration`）、`deploy/**`、`docker-compose.yml`、`.env`/`.env.example`、仓库根脚本（`*.py`）、`frontend/` 构建配置与依赖、`frontend/package-lock.json`。
- 注：本仓**无 MyBatis XML mapper**（`backend/src/main/resources` 下无 `mapper/**/*.xml`，glob 仅命中 `logback-spring.xml`），SQL 全部为 MyBatis-Plus Wrapper / 注解 SQL / JdbcTemplate。切片合同中 "resources/mapper/**/*.xml" 的搜索对象为空集，改为 Java 侧等价覆盖。
- 写端点枚举：脚本解析全部 41 个 `*Controller.java` 的 `@PostMapping/@PutMapping/@DeleteMapping/@PatchMapping` 及上下相邻注解块（含类级注解、全限定名 `@cn.dev33.satoken.annotation.SaCheckRole`）。

## 逐项结论

### 1) SQL 注入：未发现可利用注入点（结论：通过）

- **`${}` 扫描**：全仓 Java 中 `${` 仅出现在 `@Value`/`@KafkaListener`/`@Scheduled(cron)` 等 Spring 占位符（23 处，如 `LlmClient.java:39-42`、`StrategyEvaluationJob.java:77`）；**无 MyBatis XML**、注解 SQL（`@Select/@Update/@Insert`）全部使用 `#{}` 参数（`SysRoleMapper.java:22-24`、`TenantModuleMapper.java:29-60`、`DeviceInstanceMapper.java:22-24`、`AlertRecordMapper.java:22+`）。
- **JdbcTemplate 拼接面**（均为安全形态）：
  - 动态 IN 子句一律走 `placeholders(n)` 生成 `?` 串 + 参数数组（`DashboardQueryService.java:1111-1113` 及全仓 20+ 处同模式）。
  - 列名/聚合函数拼接全部来自**代码内白名单**，非用户输入：`aggCol()`/`rawFn()` 为 switch 白名单（`DashboardQueryService.java:530-544`）；`hourlyAgg` 的 `"AVG".equals(fn)` 三目（`:325,370`）；`latestRevenueSum(column)` 为 private 且唯一调用点传常量 `"total"`（`:64,80`）。
  - 可见站点过滤子句 `visibleSitesClause()` 仅拼 `?` 占位符，值经 `addVisibleSiteParams` 绑定（`DashboardQueryService.java:1086-1106`）。
  - `TimescaleContinuousAggInitializer.viewExists(viewName)`（`:124`）拼接的 `viewName` 为初始化器内部常量（ApplicationRunner 固定清单，非用户输入）。
- **ORDER BY / 动态列名**：全部 Controller 端点**无任何 sort/order/column 请求参数**（112 个写端点与全部读端点入参均为 id/siteId/日期/分页/固定枚举）；Wrapper `orderBy` 均为硬编码列。
- 定级：**无 P0/P1**。缓解性备注见问题清单 S-12（报表模板 `rowsJson` 由前端 JSON 解析后取数，指标名不进 SQL）。

### 2) 认证/授权：主干可靠，写端点角色注解存在系统性缺口（切片已登记，本轮复核确认）

- **登录强制**：`SaTokenConfigure.java:55-57` 对 `/api/**` 显式 `handler -> StpUtil.checkLogin()`（防"无注解匿名放行"），ANON 白名单 13 条（`:18-34`：login、white-label/public、device-auth/verify、emqx/authn|authz、devices/telemetry、swagger 系）。与 `ModuleAccessRules` 的 `pub()` 登记（`ModuleAccessRules.java:57-63,95,106-107,130-133,160,164`）一一对应，无漏配。
- **写端点实测**：**112 个写端点（POST/PUT/DELETE/PATCH），其中 33 个无任何层级 `@SaCheckRole/@SaCheckPermission`**（含全限定名注解已计入）。TECH-DEBT/约定的「62 写端点、9 无注解」数字已漂移（当前 112/33），口径更新见问题清单 S-01。33 个中：
  - **刻意例外 7 个**：`AuthController` login/logout/password/profile ×4（自助，`:80-85` 均校验原密码/登录态）、`DeviceInstanceController.telemetry`（匿名+业务层 API-Key，`SaTokenConfigure.java:26-28`）、`EmqxHookController` authn/authz ×2（broker 回调）。
  - **越权/约定缺口 26 个**（模块门兜底但角色门缺失，与 `ModuleAccessRules.java:113-114`「付费模块写端点另加 @SaCheckRole(admin) 控制角色」的自我约定不符）：Carbon 因子 CRUD ×3、DashboardConfig 写 ×3、OneLine 写 ×5、Report 模板写 ×3、WorkOrder 写 ×4、AlertRecord ack/recover ×2、ThingModel `/validate` ×1、ComputedPoint…（其余见 S-02 逐条）。其中 16 个（Carbon/DashboardConfig/OneLine/Report/WorkOrder）与切片 06/10/11 已登记的 P1 完全重合，本轮独立复算确认无一修复、无一误报。
  - `@SaCheckPermission` 全仓零使用（与切片 07/08 结论一致）：`sys_menu.perm` 权限码已落库、`StpInterfaceImpl` 数据源就绪，但注解未接——按钮级权限实际不存在。
- **越权面（按 id 直读 / updateById 无归属校验）**：
  - 已有守卫（抽验通过）：`DeviceInstanceService.getById:72-79`（assertSiteVisible）、`ReportService.mustGetOwned:158-165`（租户 404+站点）、`AlertRecordService.mustGet:94-100`（跨租户 404）、`StrategyService.dispatch:61-67` / `currentForDevice:313-318` / `evaluateHistory:253-254`、`DeviceAuthController` issue/revoke/rotate（assertDeviceOwned，切片 03）、`SysUserServiceImpl.assertUserMutable`（切片 01）。
  - **缺守卫**：`DeviceInstanceService.update:139-152`——`getById` 只校验旧站点，随后 `BeanUtils.copyProperties(req, entity)` 直接覆盖 `siteId`，无 `assertSiteVisible(req.getSiteId())`、不重算 `tenantId` → asset 模块租户管理员可把自有设备"挂到"他租户站点（数据投毒+可见性穿越）。与切片 02 P1 重合（复核确认成立）。
  - **缺守卫**：`ProductTemplateService` 全类无租户过滤（`list:41-44` 全表、`listByCategory:29-34`、`getById:52-58`、`create:66-74` 不设 tenantId、`update/delete` 裸 id）——与切片 02 P2-12 重合（复核确认成立）。
  - `ThingModelService`（`device/thingmodel/`）`latest/versions` 仅按 `product_id` 过滤（切片 02 P2-13，复核确认）。
- **超级管理员判定**：`TenantContextHolder.isSuperAdmin()=StpUtil.hasRole("SUPER_ADMIN")`（`TenantContextHolder.java:102-108`），`isAdmin()=hasRole("admin")`（`:117-123`），异常 fail-closed 返回 false；可见站点会话键"缺键即超管"（`:14-17,56-60`）。风险点：角色码无唯一约束且仅封 `SUPER_ADMIN` 保留码，租户可自建 code=`admin` 角色造成 isAdmin() 语义歧义（切片 01 P2-7，复核确认成立；`SysRoleServiceImpl` 新建仅校验 SUPER_ADMIN 码）。
- **会话/踢出**：停用/删除用户不踢会话（24h token 有效，切片 01 P2-2 复核确认成立）；登录限流 `LoginRateLimiter`（60s 窗 5 次，仅用户名维度、fail-open，`LoginRateLimiter.java:17-30`）——撞库防护在、可被恶意锁号+Redis 故障失效（切片 01 P3-3 复核确认成立）。`/api/device-auth/verify` 与 EMQX 回调无限流（TECH-DEBT 已登记为防御纵深欠账，复核确认仍未还）。

### 3) 租户隔离：应用层为主，逐服务复核 + 无过滤路径清单

- **总体**：RLS 已摘除（V17），隔离完全依赖应用层 `TenantContext`（fail-closed）。抽验通过的服务：Dashboard 全部聚合（`devicesByCategory:1061-1067` 可见站点过滤 + `visibleSitesClause`；`transformerLoadPct` 的 `SELECT id, transformer_kva FROM site`（`:120-121`）为全表读但仅做可见站点的容量换算，无越权输出）、`AiController` 4 端点全带 `assertSiteVisible`（`AiController.java:41,50,59,68,84`）、`BillMonthlyService.list:200-210`、`ReportService`、`AlertRecordService.page:37-40`、`StrategyService`、`DeviceInstanceService`、`SiteServiceImpl`、`TelemetryRevenueInputAssembler.findSnsByCategory:105-110`（site_id 条件）。
- **无租户过滤的读写路径（本轮清单）**：
  1. `ProductTemplateService` 全类 + `ThingModelService.latest/versions`（上文；切片 02 已登记）。
  2. `OperationLogController.page:39-53`：查询无 tenant_id 条件——但模块门 `any("/api/operation-logs/**","admin")`（`ModuleAccessRules.java:152`）为纯 admin 门 → 非超管 403（`TenantModuleInterceptor.java:45-46`），当前不可利用；**护栏单点在模块门**，一旦规则改为多模块或超管判定变更即跨租户审计泄露。P3 加固项（S-08）。
  3. `PlatformOverviewController` 全部 JdbcTemplate 跨租户直查（`:45-95`）——类级 `@SaCheckRole("SUPER_ADMIN")`（`:26`）+ admin 门，属平台设计面，不算越权。
  4. `SiteScopeSupport.withTenantSiteScope`（`common/support/SiteScopeSupport.java:30-40`，按 tenantId 查站点）——租户参数由调用方传入，未发现跨租户调用点（内部工具类）。
- **Redis key 清单**（全仓 `StringRedisTemplate`/`RedisTemplate` 使用点）：`device:state:{sn}`（遥测实时状态，`TelemetryService:92-101`）、`login:fail:{username}`（`LoginRateLimiter:24`）。两 key 均不含租户段：前者安全依赖 `device_instance.sn VARCHAR(128) NOT NULL UNIQUE`（`V1__init_schema.sql:126`）全局唯一 + 读路径 `getById` 站点守卫（`DeviceInstanceService:169-173` 经 `getById`），无跨租户碰撞；后者用户名全局唯一。**未发现租户可互踩的 Redis key**。
- **文件/导出**：全仓业务代码无 `MultipartFile`/`File`/`Files.` 读写（仅 `OpLogAspect.java:202` 注释提及）；两处导出（`BillingController.exportMonthly:192-206`、`ReportController.export:77-116`）均经 `assertSiteVisible`/`mustGetOwned` 过滤后写响应流，文件名服务端生成+URLEncoder，**无路径穿越面**。
- `TenantModuleInterceptor`（`:29-64`）：OPTIONS 放行、纯 admin 门 403 非超管、enabled 命中放行、expired 续费文案、未开通 403；tenantId 缺失 fail-closed（`:48-49` 空集）。`ModuleCoverageValidator` 启动期 fail-fast 校验 `/api` 端点全覆盖（TECH-DEBT 2026-11-03 登记，`ModuleAccessRules.isCovered:208-215` + 类存在）。
- **未核查项**：见文末。

### 4) 秘钥/凭据：仓库无生产秘钥；默认口令问题为已知最大风险

- **.env 未入库**：`git check-ignore .env` → IGNORED；`git ls-files .env` → 空。`.env.example` 为占位值（change-me）。`docker-compose.yml:8` 注释明确"凭据一律从环境变量注入"，DB/Redis/EMQX 密码均 `${VAR:?}` 强制注入（`docker-compose.yml:17,30,43`）。
- **明文默认口令入库**：`V2__seed_data.sql:4-8` 注释含 `admin / admin123（BCrypt，首次登录后请修改）`，同一口令硬编码在仓库根脚本 `clean_tpl3_dup.py:22` 与 Playwright e2e 配置中（计数见 S-04）。无首登强制改密、无复杂度校验（切片 01 P1-3 复核确认成立）。**建议：轮换默认口令 + 迁移注释与脚本改为引用环境变量**。
- **配置注入**：`application.yml:75-84` LLM/webhook 全部 `${ENV:}` 空默认；`application-prod.yml` DB/Redis 全 `${ENV}`；dev 的 `change-me` 占位为预期失败设计（`application-dev.yml:17-20` 注释）。`energy.license.secret` 未配置=启动随机（重启作废未激活码），配置须 ≥32 字符 fail-fast（切片 01 §3.5，`LicenseService.java:64` 空默认）。
- **敏感日志**：`OpLogAspect` 脱敏 password/oldPassword/newPassword/code（切片 01 §3.6，复核 `:202-204` 跳过不可序列化对象）；`LlmClient.chat` 仅 log 非 2xx 响应体（截断 300 字符，`:92,117-119`），不打印 apiKey；`WebhookNotifier` 不打 secret（`:39-58`）。`sa-token.is-log: false`（`application.yml:40`）。SQL 日志走 Slf4j（`application.yml:26`）——参数值会进日志但无密码列。未发现秘钥打印。
- **git 高熵扫描**：`git grep` 检索 JDBC 带凭据连接串 / PRIVATE KEY / AKIA / ghp_ token → 零命中。

### 5) 输入安全

- **DTO 校验**：主流写端点 `@Valid` 齐全（设备/站点/电价/用户/租户开通等）。缺口（与切片重合）：`OrgUserController.update:55`、`OrgRoleController.create/update:49,56`、`SystemUserController.setUserMenus`（切片 01 P2-1 复核确认）；`UserSaveReq.password` 无 @Size（切片 01 P2-3 复核确认）；`CarbonController` 因子/`ReportController` 模板/`WorkOrderController` 用裸实体或手工校验（`CarbonService.createFactor:152-181` 手工范围校验，`ReportService.validate`）——手工校验可兜住数值范围，但风格不一致。
- **SSRF**：服务端出网仅两处——`LlmClient`（`base-url`/`api-key` 全部配置注入，`LlmClient.java:39-42`；URL 不含用户输入）与 `WebhookNotifier`（`energy.notify.webhook-url` 配置注入，`WebhookNotifier.java:39`）。**无用户可控 URL 出网点 → 无 SSRF 面**。备注：白标 logoUrl/faviconUrl 存外部 URL 由浏览器加载（`WhiteLabelUpdateReq`），属前端面而非 SSRF。
- **路径穿越**：无文件上传/下载静态路径；导出文件名 `URLEncoder.encode` 后写 `Content-Disposition`（`ReportController.java:107-111`、`BillingController.java:197-201`）→ CRLF 注入与穿越均不可能。
- **XSS**：后端 `XssFilter` 仅转义 query/form 参数、跳过 JSON body 与 multipart（`XssFilter.java:19-24,39-42`）→ JSON 字段（设备名/工单内容/SVG JSON 等）原样入库，依赖前端转义。前端实测 **`v-html` 全仓零使用**（唯一相关注释 `AiInsightCard.vue:65` 明言"纯文本渲染避免 v-html"，LLM 输出走纯文本行解析）；一次图 SVG 由 `parseOlSvg` 解析为结构化节点后由 `OneLineRenderer` 组件渲染（`Designer.vue:170`、`RuntimeView.vue:106`），**非内联 SVG 注入**。结论：当前无已证实 XSS 注入点；风险依赖"前端保持零 v-html"这一约定（S-10）。
- **CSRF/CORS**：后端**无任何 CORS 配置**（grep 零命中）→ 默认同源，无误配；鉴权 token 走 `Authorization` 头。但 Sa-Token 默认 `is-read-cookie=true`（`application.yml:33-40` 未显式关闭），登录后 token 亦写入 Cookie，跨站请求可能带凭据——依赖浏览器默认 SameSite=Lax 兜底（现代浏览器阻止跨站 POST 带 Cookie）。P3 加固：显式 `is-read-cookie: false` 或配置 cookie sameSite（S-11）。
- **Actuator/knife4j 生产暴露**：`application.yml:110-117` 暴露 health,info,metrics,prometheus；**prod profile 收敛为仅 health**（`application-prod.yml:21-24`）且 swagger/knife4j 关闭（`:16-20`）；nginx 对 `/doc.html|webjars|v3/api-docs|swagger-resources` 直接 404（`deploy/nginx.conf:39-41`），`/actuator` 未代理（落入 SPA fallback）。**但 `application.yml:10` 默认 `spring.profiles.active: dev`**：裸 `java -jar` 不带 profile 时以 dev 启动 → metrics/prometheus 无鉴权暴露 + **遥测模拟器自动开启毒化计费**（`application-dev.yml:36-39`）。compose 与 Dockerfile 未设 profile 默认值兜底（compose 有 `SPRING_PROFILES_ACTIVE: prod`，`docker-compose.yml:92`；Dockerfile 无 ENV）。P2（S-06）。
- **限流/暴破**：登录有限流；`/api/device-auth/verify`、EMQX 回调、SSE 订阅无限流（TECH-DEBT 与切片 03 I-18 已登记，复核确认未还）。SSE 全局 2000 上限无租户配额（切片 03 I-12）。
- **上传大小/类型**：无上传端点；nginx `client_max_body_size 2m`（`nginx.conf:35`）；spring multipart 默认值未改（无业务面）。

### 6) 依赖 CVE：与 TECH-DEBT 登记一致，无新增高危命中

后端（`backend/pom.xml`）：

| 依赖 | 版本 | 判定 |
|---|---|---|
| Spring Boot | 3.3.5（Framework 6.1.x） | TECH-DEBT 已登记 3.3 线 EOL/6.1 CVE 无 OSS 补丁；**仍成立**（未升级）。缓解靠 property 覆盖 |
| Jackson | jackson-bom **2.18.12**（覆盖） | 已高于 2.17 线 CVE 集，**登记缓解有效** |
| Tomcat | **10.1.61**（覆盖） | 有效；`mvnrepository` 当前 10.1.x 线为最新段 |
| PG JDBC | **42.7.14**（覆盖） | 有效 |
| commons-io | **2.14.0**（覆盖） | CVE-2024-47554 缓解有效 |
| EasyExcel | 3.3.4 → POI 4.1.2 | TECH-DEBT：CVE-2025-31672 仅解析型、本项目仅导出——**验证成立**：全仓无 `EasyExcel.read`（grep 仅 2 处 `.write`）；触发条件"加 Excel 导入前必须升 POI"仍挂 |
| Knife4j | 4.5.0 | prod 已禁（`application-prod.yml:16-20`）+ nginx 404 双保险，**登记缓解有效** |
| MyBatis-Plus | 3.5.9 | CVE-2024-35548 影响 ≤3.5.6（Snyk/GitHub advisory）→ **不受影响** |
| Sa-Token | 1.39.0 | CVE-2023-44794/CVE-2023-43961（路径规范化绕过）修复于 1.35/1.36 线 → 不受影响；**CVE-2025-15117**（SaJdkSerializer ObjectInputStream 反序列化，≤1.44.0，低危 CVSS 2.3）：本项目用 sa-token-redis-jackson + 未引用 `SaJdkSerializer`（grep 零命中）→ **不适用**，升级 Boot 时顺带升 Sa-Token 即可（S-13 备注） |

前端（`frontend/package.json` + `package-lock.json` 实锁版本）：

| 依赖 | lock 实锁 | 判定 |
|---|---|---|
| axios | **1.21.0** | 高于 CVE-2025-27152（<1.8.2 SSRF/URL 绕过）与 CVE-2024-39338 修复线 → 不受影响 |
| vite | **5.4.21** | 高于 CVE-2025-30208（<5.4.15 fs deny 绕过）等 5.4 线修复 → 不受影响 |
| esbuild | 0.21.5（dev only） | CVE-2025-24033（dev server 请求泄露）仅影响 dev server，构建产物不受影响 → 信息级 |
| vue/element-plus/echarts | 3.5.44 / 2.14.7 / 5.6.0 | 未见命中本版本段的已知 CVE |
| rollup | 4.66.0 | 高于 CVE-2024-...（DOM Caching 污染）修复线 |

CI 无自动化依赖扫描（TECH-DEBT 已登记，仍成立）。

## 问题清单

> [P0] 致命 [P1] 严重 [P2] 一般 [P3] 轻微。编号 S-xx 为本轮口径；标注"复确认"指切片已登记、本轮独立复核仍成立。

| 编号 | 等级 | 位置 | 描述 |
|---|---|---|---|
| S-01 | P2 | `common/config/ModuleAccessRules.java:113-114`、TECH-DEBT「62 写端点」 | 写端点规模口径漂移：实测 112 个写端点、33 个无角色注解（刻意例外 7、缺口 26），「62/9」的登记数字已过时，审计口径应更新，否则后续新增端点对照失真 |
| S-02 | P1 | `CarbonController.java:47-61`、`ReportController.java:46-60`、`DashboardConfigController.java:40-55`、`WorkOrderController.java:43-68`、`OneLineDiagramController.java:41-69` | 18 个付费模块写端点无 `@SaCheckRole`，违反 `ModuleAccessRules:114` 自我约定；普通租户用户（非 admin 角色）可改碳因子/报表模板/看板/工单/一次图（复确认切片 06/10/11 P1，均未修复） |
| S-03 | P1 | `DeviceInstanceService.java:139-152` | update 不校验新 siteId/不重算 tenantId，asset 租户可把设备挂到他租户站点（复确认切片 02 P1，未修复） |
| S-04 | P1 | `db/migration/V2__seed_data.sql:4-8`、`clean_tpl3_dup.py:22` | 默认超管口令明文出现在迁移注释与仓库脚本（及 e2e 配置），无首登强制改密/复杂度校验（复确认切片 01 P1-3；建议口令轮换+脚本改环境变量引用） |
| S-05 | P1 | `iot/auth/EmqxHookController`、`docker-compose.yml:34-44` | EMQX 回调无共享密钥/限流（Key 探测+租户映射泄露面）；compose 未挂载 `deploy/emqx/emqx-auth.hocon`、未传 MQTT 平台凭据 → 默认部署 broker 无鉴权（复确认切片 03 I-02/I-18，未修复） |
| S-06 | P2 | `application.yml:10,110-117`、`backend/Dockerfile`、`docker-compose.yml:92` | 默认 profile=dev：裸 `java -jar` 即无鉴权暴露 metrics/prometheus 且开启遥测模拟器（毒化计费输入）；Dockerfile/compose 未兜底 SPRING_PROFILES_ACTIVE |
| S-07 | P2 | `ProductTemplateService.java:29-98`、`ThingModelService.latest/versions` | 产品/物模型读写零租户过滤、create 不落 tenantId（复确认切片 02 P2-12/13，未修复） |
| S-08 | P3 | `OperationLogController.java:39-53` | 操作日志查询无 tenant_id 条件，当前仅靠纯 admin 模块门兜底（非超管 403）——单点护栏，建议查询补租户条件作纵深 |
| S-09 | P3 | `OrgUserController.update`、`OrgRoleController`、`UserSaveReq.password`、`ThingModelController /validate` | @Valid/@Size 缺口复确认（切片 01 P2-1/P2-3）；`ThingModelController.java` `/validate` 无角色注解（仅校验功能，无数据面，P3） |
| S-10 | P3 | `XssFilter.java:19-24`、前端全仓零 v-html（实测） | JSON body 不转义、依赖前端约定不引入 v-html/innerHTML；建议以约定+lint 规则固化（`vue/no-v-html` 未启用） |
| S-11 | P3 | `application.yml:33-40` | Sa-Token 未显式 `is-read-cookie: false`/sameSite，token 双通道（头+Cookie）扩大 CSRF 面，当前靠浏览器默认 Lax 兜底 |
| S-12 | P3 | `deploy/nginx.conf:35`、`backend/Dockerfile:4` | Dockerfile EXPOSE 8082 与应用端口 8080（`application.yml:2`）不一致，compose `8082:8082` 映射为死映射（后端仅经 nginx 可达——非安全暴露，属部署漂移备注） |
| S-13 | P3 | `backend/pom.xml:24` | Sa-Token 1.39.0 落在 CVE-2025-15117 声明影响段（≤1.44.0），本项目确认不适用（未用 SaJdkSerializer）；Boot 大版本升级时同步升级即可 |

**本轮新发现 P0：无。P1：S-01~S-05 中 S-02/S-03/S-04/S-05 为"复确认未修复"（首轮登记在切片 01/02/03/06/10/11），S-06/S-07/S-08 为本轮新增（P2/P3）。**

## 与切片报告冲突处的裁定

| # | 冲突点 | 裁定 |
|---|---|---|
| 1 | 切片 01 称 `PUT /api/white-label` 有 `@SaCheckRole(SUPER_ADMIN\|admin)`；本核脚本初判"无注解" | **切片 01 对**。注解为全限定名 `@cn.dev33.satoken.annotation.SaCheckRole`（`WhiteLabelController.java:52`），初扫正则按 `@SaCheckRole` 字面匹配漏判；已改为后缀匹配复核，同类全限定名注解（`ProductTemplateController.java:49,56,64`、`RevenueController.java:41`）均已计入有守卫集合 |
| 2 | TECH-DEBT/合同称「62 写端点、9 无注解」 | **数字过时**。实测 112 写端点、33 无角色注解（本报告 §2）。TECH-DEBT 登记时点（11-03）后的端点增长未回写账本，建议按 S-01 更新口径；9 个中的刻意例外清单（auth/telemetry/emqx/verify）仍与现状一致 |
| 3 | 切片 03 I-05 称生产 nginx 未关 proxy_buffering 影响 SSE | **维持切片 03 判定**（`deploy/nginx.conf:25-30` 实读确认无 `proxy_buffering off`/超时放大；本轮仅复核，不改判） |
| 4 | 切片 01 P2-2「停用用户不踢会话」与本核 §2 | **一致**：全仓无 `StpUtil.kickout/logout(loginId)` 调用（grep 复核），切片正确 |
| 5 | 切片 02 P1「update 可改 siteId 无守卫」 | **切片 02 对**（`DeviceInstanceService.java:139-152` 实读逐行确认，本报告 S-03） |
| 6 | 无 | 其余抽查项（告警 ack/recover 租户 404、策略下发守卫、AI 端点 assertSiteVisible、报表/账单导出过滤）与切片 01/02/04/06/09/10 结论一致，无冲突 |

## 未核查项说明

- **git 历史深扫**：仅对当前 HEAD 做了模式扫描（JDBC 带凭据串/私钥/云 AK/token），未逐提交回溯（历史中是否曾提交过已轮换口令未验证；`git log -p` 全量扫描成本高，且 .env 自始 gitignore）。
- **运行时验证**：合同禁止构建/测试/启动 → 未做动态验证（匿名端点实测、限流实击、CVE 复现）。
- **`mobile/` 移动端**：不在本次范围（main 未列入；切片 03 提及其 API 为纯壳）。如需另开专项。
- **frontend 深度**：仅核查构建配置/依赖锁定/`v-html` 与 XSS 渲染面，其余前端面（路由守卫细节、stores）归 FrontendCrosscut 同伴，不重复。
- **Kafka/EMQX broker 层安全**（Kafka 无认证 `docker-compose.yml:47-70`、EMQX Dashboard 18083 对宿主机映射 `:44`）：切片 03 已登记 I-02 部署面问题，本轮未重复展开 broker 加固专项。
