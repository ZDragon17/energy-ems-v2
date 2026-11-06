# 异构代码审查报告：积木授权 + 平台概览 + 场景切换器

## P0（必修）

**[P0-1] TenantLicenseController 未见角色注解——激活码签发/开通接口可能裸奔（存疑：若角色约束在 SaTokenConfigure 集中配置，请指出并附证据；否则成立）**
- 位置：`TenantLicenseController.java` 类级/方法级全文
- 触发：`/api/licenses/generate`、`/grant`、`/revoke`、`/status/{tenantId}` 仅受 `ModuleAccessRules.any("/api/licenses/**", "admin")` 保护——admin 是 **FREE 积木**，任何 tenant_module 含 admin 行的租户，其**任意登录用户**（含普通操作员）均可：签发任意模块任意年限激活码、对**任意 tenantId** grant/revoke、查询任意租户授权状态。
- 后果：越权签发 = 授权体系整体失效；与实现描述「SUPER_ADMIN/admin 角色 @SaCheckRole」不符，所给终态代码中注解不存在。
- 修法：类级补 `@SaCheckRole`（或项目等效机制）限定平台角色；**`activate/{tenantId}` 另需归属校验**——tenantId 必须等于 `TenantContext.getTenantId()` 或调用方持 SUPER_ADMIN，否则跨租户写。
- 次生问题：`activate` 归 admin 模块规则意味着「租户自助激活」以该租户已开通 admin 积木为前提，新租户若无 admin 行则激活入口被拦截器 403 挡死（死锁）。需明确运营约定（新租户种子必含 admin 行）或将 activate 移出模块门并靠归属校验自保。

## P1（必修）

**[P1-2] `LicenseService.activate` 遗漏缓存失效**
- 位置：`LicenseService.java` `activate()` 方法尾（对比 `grant()`/`revoke()` 均调 `tenantModuleProvider.invalidate`）
- 触发：客户输入激活码成功后 60s TTL 内，该租户任何已触发过 `enabledModules` 的请求仍读旧缓存 → 已激活积木仍 403
- 后果：「激活成功但功能不可用」，与 grant/revoke「立即生效」口径不一致；用户侧表现即 bug
- 修法：`activate()` 循环后补 `tenantModuleProvider.invalidate(tenantId)`

**[P1-3] `visibleMenuPaths` 未过滤 `expires_at`——菜单裁剪与拦截器/登录口径分裂**
- 位置：`SysMenuServiceImpl.java` `visibleMenuPaths()` 第 1 步查询：`eq(enabled,1)` 后**无 expiresAt 条件**
- 触发：premium 积木过期的租户：`AuthServiceImpl` 的 modules（走 provider，已过滤）不含该模块，但 menuPaths/menuTree（直查 mapper，未过滤）仍含 → 菜单照常渲染
- 后果：「到期自动降级」只挡 API 不藏菜单，用户看到菜单点进去全 403——与产品意图（降级/续费引导）相反；同一租户两套模块视图互相矛盾
- 修法：改为注入 `TenantModuleProvider`（system 层依赖 common SPI 已有先例，AuthServiceImpl 即如此），或查询补 `.and(w -> w.isNull(expiresAt).or().gt(expiresAt, now))`，与拦截器单一口径

**[P1-4] `/platform`（V40）未登记 ModuleCatalog，将被模块裁剪吃掉**
- 位置：`V40__platform_menu_seed.sql` 新增 `'/platform'`；`ModuleCatalog` admin.menuPaths/menuPrefixes 均不含；`ModuleCatalogTest`/`ModulePathRegistryTest` 的 `SEEDED_C_PATHS` 也未收录
- 触发：任何 modules 非空的租户（含演示租户 1），`moduleOf("/platform")=empty → orElse(false)` → 菜单被裁；`login.vue` 的 `menuPaths.includes('/platform')` 恒 false → 平台分流失效
- 后果：本轮主打功能「平台运营概览」在真实数据下不可达；两道防漂移测试双双漏拦——测试清单是手抄的，与 V40 种子不同步即失效，讽刺地复现了它要防的漂移
- 修法：`/platform` 并入 admin 模块 menuPaths；两测试清单补 `/platform`；**根治**：测试改为读 Flyway 迁移文件解析种子路径，而非维护第二份手抄清单

**[P1-5] Licenses.vue 模板标签配对损坏（存疑：与「vue-tsc 绿」矛盾，若属粘贴行序错乱请忽略；若实际代码如此则必修）**
- 位置：`Licenses.vue` toolbar：`<el-select ... />` 已自闭合，随后 `</el-radio-group>` 之后又出现 `<el-option ... />` 与 `</el-select>`
- 触发：编译即 `@vue/compiler-sfc` invalid end tag；或 el-option 游离渲染异常
- 修法：恢复为 `el-select > el-option` 包裹结构

## P2

**[P2-6] 激活码无租户绑定、可无限重放**
- 位置：`LicenseService.codeFor` payload 仅 `{modules, expiry}`
- 触发：同一码可在 N 个租户激活；签发页亦无租户选择
- 后果：多租户 SaaS 场景下按租户计费模型收入漏洞（私有化单租户部署影响小）。鉴于「商业软保护」定位，可接受但应明示；至少建议 payload 加 `tenantId` 绑定（签发时选租户，activate 校验一致），或记录激活明细用于对账

**[P2-7] HMAC 密钥熵无下限校验——弱配置口令可离线爆破**
- 位置：`LicenseService` 构造器 `configuredSecret.getBytes(UTF_8)`
- 触发：运维配置 `energy.license.secret: ems2024`（8 字符）；攻击者持任一有效激活码离线字典爆破 secret → 无限伪造
- 后果：签名机制形同虚设
- 修法：启动校验配置密钥 ≥32 字符，不足则 fail-fast（或强 log.error 级别告警）；文档给出 `openssl rand -base64 32` 推荐

**[P2-8] Controller 入参健壮性：多处 500 替代 400**
- 位置：`TenantLicenseController`：`body.get("modules")` 直接 `(List<String>)` 强转（传字符串 → CCE）；`Long.valueOf(String.valueOf(body.get("tenantId")))`（"abc"/1.5 → NFE）；`LocalDate.parse(expiry)` 的 `DateTimeParseException` 非 `IllegalArgumentException`，逃逸外层 catch → 500；`LicenseService.activate` 内 `node.get("expiry")` 为 null → NPE（签名保护下低危）
- 修法：换 DTO + `@Validated`，或手工 instanceof/try-catch 统一转 400

**[P2-9] 防漂移防线单向：规则表引用未注册模块码时静默失效**
- 位置：`ModuleAccessRules.RULES` anyOf ↔ `ModuleCatalog.BY_CODE`
- 触发：规则中模块码拼错（如 `evcss`）→ `enabled.contains` 永假 → 该 API 对全员 403（premium 去 admin 兜底后连旁路都没）；现有测试只断言 catalog→rules 方向
- 修法：`ModuleAccessRules` 暴露 package-private 的引用模块码集合，测试断言 ⊆ `ModuleCatalog` codes

## P3

- **[P3-10]** `ModuleCatalog.moduleOf` 前缀为裸 `startsWith`（非段边界）：`/system` 会吞掉 `/system-foo` 类未来路径。改 `path.equals(prefix) || path.startsWith(prefix + "/")`
- **[P3-11]** `PlatformOverviewController.licenseExpiring` 仅 `> now()`，**已过期**的 premium 不在提醒内——恰恰最需要续费的租户不可见；`tenantCount` 以 `sys_user` 去重近似（已知边界）
- **[P3-12]** `LicenseService.status()` 每积木一次 `selectOne`（15 次/请求，N+1）；`secretNote` 死字段；`import PostConstruct` 未用；`AuthServiceImpl.tenantModuleMapper` 已成死字段
- **[P3-13]** `grant()` 不校验 tier（可 grant FREE 积木，无害但语义松）；`activate` 不重复校验 premium（签发侧已挡，签名保护下可达）
- **[P3-14]** 全链路 `LocalDateTime` 无时区，容器时区漂移会导致过期判定偏移（项目既有口径，激活码跨时区交付时值得知晓）；前端 `daysLeft` 按浏览器本地时区解析无时区字符串，两端口径独立
- **[P3-15]** `Licenses.vue`：激活成功未清空 `activateCode`（重开对话框残留）；`onRevoke` 无 loading/防重；`Overview.vue` `useRouter` 导入未用、模板内 `data.data.value as ...` 风格怪（嵌套 ref 不自动解包所致，功能正确）
- **[P3-16]** `ModulePathRegistryTest.spotCheckMappings` 注释「工单→alert」与断言 `workorder` 不符（笔误，测试本身正确）
- **[P3-17]** 拦截器 anyOf（任一命中放行）与菜单裁剪（单模块归属）天然存在缝隙：只开通 B 的租户手工输 URL 可触达归 A 的页面（API 可用）；以及 `openBigscreen` 对无 bigscreen 租户仍显示入口（守卫会拦，纯 UX）
- **[P3-18]** `login.vue` 分流依赖 `userStore.login` 返回时 menuPaths 已就绪（store 未给全文，若 menus 拉取在 login 之后异步触发，admin 首登可能落到 fallbackRoute；建议确认 login action 内串行）

## 确认做对的地方（简记）

验签先于 JSON 解析、`MessageDigest.isEqual` 常量时间、签名截 128 位（商业定位可接受）、secret 空值随机 + warn、拦截器 fail-closed（tenantId 缺失拒 403）、403 文案区分未开通/已过期、OPTIONS 放行、DuplicateKeyException 并发回读、`ModuleCoverageValidator` 未登记端点 fail-fast、localStorage 场景值经 `codes.includes` 白名单校验（注入/XSS 无面）、`window.open` 带 `noopener`、前端插值全部走 Vue 转义、JdbcTemplate 直查零拼接（SQL 注入无面）。

---

## 结论：**需修复后通过**

**必修条目：P0-1（待确认，成立则必修）、P1-2、P1-3、P1-4、P1-5（若粘贴如实）**

核心逻辑（验签、过期判定、拦截器、激活码结构）质量良好；但「激活不刷缓存」「菜单裁剪不过期」「新菜单漏登记注册表且测试同步漏抄」三处一致性缺口，正好落在本轮功能的主干叙事（到期自动降级、平台概览可达）上；外加角色注解的存疑缺失涉及授权体系存亡，须优先澄清。P2-6/P2-7 不阻断本次合入，但建议进入下一迭代 backlog。