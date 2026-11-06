# 异构复审：P2/P3 清偿增量

复审对象：租户绑定 / 密钥熵下限 / 入参 400 化 / 反向防漂移 / 段边界 / 到期提醒 / 断环 SPI。验证结论可信（266 单测 + 80 IT + ArchUnit 绿 + 运行时冒烟），下列问题多集中在**授权边界**而非加密/签名正确性。

---

## P0

无（无注入、无 RCE、无签名伪造面）。

---

## P1

### P1-1 平台概览接口无角色门，任意登录用户可读全租户数据（跨租户披露）
- **文件/位置**：`PlatformOverviewController.java` 类级注解；对应 `ModuleAccessRules` 中 `any("/api/platform/**","admin")`。
- **触发**：任意已登录用户 → `GET /api/platform/overview`。
- **根因**：类注释写「admin 模块 + SUPER_ADMIN/admin 角色」，但**类上没有 `@SaCheckRole`**；模块门 `admin` 是 `Tier.FREE` 且每个租户种子必含（`ModuleCatalog` 明确 admin=FREE），模块门对任何租户用户恒过。
- **后果**：`tenantCount/siteCount/deviceCount/...` 的 SQL **不带 tenant_id 过滤**（全局聚合），`licenseExpiring` 还逐行返回**其他租户的 `tenant_id`+`module_code`+`expires_at`**。租户内无 admin 角色的普通操作员都能拉全平台租户清单与全量授权明细。
- **修法**：类级加 `@SaCheckRole("SUPER_ADMIN")`（平台专属），或对该路径加独立平台守卫；`licenseExpiring` 保留全平台但必须被角色门锁死。

### P1-2 `/api/licenses/grant|revoke|generate|status` 对 `admin` 角色无租户作用域约束（计费绕过 / 跨租户读写）；只有 `activate` 做了这个检查
- **文件/位置**：`TenantLicenseController.java` `generate/grant/revoke/status`；对照 `activate` 已有 `tenantId.equals(current) || SUPER_ADMIN` 门。
- **触发**：持有 `admin` 角色的用户（由 `activate` 区分 SUPER_ADMIN、注释「杜绝**租户内**普通操作员越权」推断，`admin` 即**租户管理员**）→ `POST /api/licenses/grant {tenantId:自己的租户, module:"storage", expiry:null}`。
- **后果**：
  1. `grant` 走 body 传入的 `tenantId`（无 ==current 校验），`expiry=null` = **永久**。租户管理员可**直接给自己开通全部 premium，完全绕过付费**——这是计费模型的致命缺陷（按商业重要性建议按 P0 对待）。
  2. `generate` 同样可自签自激；可对任意 `tenantId` 签发（虽有签名，但签发能力被下放）。
  3. `status/{tenantId}`、`revoke` 可跨租户读/改他人授权状态。
- **修法**：`grant/revoke/generate` 若 `admin` 属租户角色，则非 SUPER_ADMIN 强制 `tenantId==TenantContext.getTenantId()`；`grant` 的「开通」本身建议整体收敛到 SUPER_ADMIN（它是平台侧计费动作，不该下放）。**存疑**：若实证 `admin` 为平台专属角色且租户侧从不持有，则本项降为文档澄清；请给出角色分配证据。前端 `/admin/licenses` 会同时显示「签发/激活」按钮，需一并按角色显隐。

---

## P2

### P2-1 `generate` 的业务校验未 400 化，与 `grant/revoke` 不一致（P2-8 未闭合）
- **文件/位置**：`LicenseService.generate` 内 `throw new BusinessException("...")` 多处（模块数、到期范围、非 premium、未知积木）；对照 `grant/revoke` 均显式 `new BusinessException(400,...)`。
- **触发**：`/licenses/generate` 传 0 个或 >20 个模块、过期/超 5 年到期日、免费模块码、未知积木码。
- **后果**：运行时只验证了 `tenantId=abc`、`bad-date`（均由 Controller 显式 400）。上述业务校验走 `BusinessException(String)` 默认码——**若默认非 400，则这些 bad request 返回非 400，P2-8「入参 400 化」在 generate 路径未达成**。
- **修法**：确认 `BusinessException(String)` 默认业务码；若不为 400，generate 内全部显式带 400。**存疑**需看 `BusinessException` 构造默认值。

### P2-2 密钥熵下限用「字符数」而非「熵」，且 fail-fast 会把整站启动锁死
- **文件/位置**：`LicenseService` 构造器 `configuredSecret.length() < MIN_SECRET_CHARS`。
- **误伤面**：24 字符的 base64（=192bit 随机 16 字节 → base64 24 字符）熵已够，却因 <32 被拒；反之 `"aaaa...a"`(32×'a') 或 `"mypassword                      "`(尾部补空格凑 32) 熵≈0 却通过。
- **启动面**：构造器抛 `IllegalStateException` → LicenseService 是 `@Service`，**整个应用启动失败**。升级/迁移若残留旧短密钥，非授权功能也一起宕。v1 未上线降低了现实风险，但属运营炸弹。
- **修法**：判定改为解码后字节熵（如 base64 解码 ≥16 字节，或最小熵估算）；或生产 fail-fast、非生产 warn；至少把「短密钥」从整站 fail-fast 降级为「授权子功能不可用 + 明确告警」。

### P2-3 前端 `revoking` 防重存在确认框竞态，且是全局单 flag
- **文件/位置**：`Licenses.vue` `onRevoke`——`revoking.value=true` 在 `await ElMessageBox.confirm(...)` **之后**。
- **触发**：快速点多次「吊销」（或点不同行）→ 确认框可叠开多个；此时 `revoking` 仍为 false，按钮未禁用。
- **后果**：多个确认并发 resolve → 并发 `revokeLicense`；且 `revoking` 是单一全局 flag，任意行吊销会禁用**所有行**按钮（误伤 UX）。另外 `await confirm` 未包 try/catch，用户取消会抛未处理 rejection。
- **修法**：进入 confirm 前即置 pending（或维护行级 `Set<code> pending`）；confirm 用 `.catch(()=>{})` 吞取消。

### P2-4（存疑）`activate/grant` 的「DuplicateKeyException → 回读更新」在 PostgreSQL 上可能整体失效
- **文件/位置**：`LicenseService.activate`（及 `grant`）`catch (DuplicateKeyException e) { selectOne...; updateById... }`，方法 `@Transactional`。
- **触发**：两请求并发对同一 `(tenant_id, module_code)` insert。
- **后果**：PG 在唯一约束冲突后**当前事务进入 aborted 态**，catch 内的 `selectOne/updateById` 会在 aborted 连接上执行 → 抛「current transaction is aborted」→ 整事务回滚 → 500。即「并发激活优雅恢复」路径在 PG 上不生效，且若多模块激活在中间失败，前面模块也被回滚。
- **修法**：改 `INSERT ... ON CONFLICT (tenant_id, module_code) DO UPDATE`（PG 原生 upsert），或用 `REQUIRES_NEW` 隔离插入、冲突后新事务重读。**存疑**需确认唯一约束确实存在且该路径未被并发测试覆盖（现 266 单测大概率未覆盖）。

---

## P3

- **P3-1 `codeForLegacy` 暴露面**：包级方法留在 main 生产类的同包内，任何 `com.energy.system.service` 下的类可误调用生成旧格式码。虽需代码级访问、非安全边界，但建议移到测试源（`codeFor` 因被 `generate` 调用须留 main，`codeForLegacy` 可移）。
- **P3-2 `activate` 对已签名 payload 的非空/解析防御缺失**：`node.get("expiry").asText()`、`node.get("modules").forEach`、`LocalDate.parse` 未接 `DateTimeParseException`——payload 缺字段/格式异常 → NPE/DateTimeParseException → 500。需持有 secret 才能构造，风险低，但建议与 tenantId 检查一样做防御。
- **P3-3 `activate` 覆写 `expires_at` 不做 MAX(existing,new)**：重放一张**更早到期**的码（同租户、签名有效未过期）会把已有长授权**缩短**为该码到期日（同租户自伤或被泄漏旧码降级）。建议取 `max(现有, 新)`。
- **P3-4 输入类型细节**：`reqTenantId` 对 `Number` 用 `longValue()` 截断（JSON `1.9`→`1`）；`reqModules` 硬编码 `>20` 与 `MAX_MODULES` 重复，未来改常量会漂移。
- **P3-5 查询形态**：`status` 循环内每模块 `selectOne`（15 次 N+1）；`overview` 的 `licenseExpiring` 无 `LIMIT`，`enabled=1` 的历史过期行会随时间累积。
- **P3-6 `AuthServiceImpl` 残留未使用 import** `com.energy.system.entity.TenantModule`（改用 `tenantModuleProvider` 后已无用）。
- **P3-7 旧码过期提示顺序**：`activate` 先判过期再判 tenantId，故**已过期的旧格式码**返回「已过期」而非「缺少租户绑定」（与「旧格式→400 提示重签」的验收口径略有出入，仅在过期旧码这一交叉场景）。属 UX 细节。

---

## 断环后 `AuthServiceImpl` 语义等价性（专项确认：通过）

- `VisibleSitesProvider.visibleSiteIds` 的 `null=超管` 语义由 `VisibleSitesProviderImpl` **原样透传** `ISiteService.getVisibleSiteIds`（仍以 `ADMIN_USERNAME` 判定超管返回 null）。`AuthServiceImpl` 侧 `visibleSiteIds == null ? null : new HashSet<>(...)` 对 `TenantContext` 与 `SaTokenConfigure.storeSession` 两处均保留 null→超管分支，**语义完整等价**。
- Bean 图：`AuthServiceImpl → VisibleSitesProviderImpl → SiteServiceImpl → SysUserMapper`（Mapper 无反向依赖）终止，无 Spring 环；ArchUnit 也已绿，环确已断开。
- 唯一残留关注（非阻断）：若存在「仅加载 system 上下文」的切片测试，`VisibleSitesProvider` 实现缺失会致上下文失败——全量 verify 已过，暂不成立。

---

## 结论

**需修复后通过。**

**必修**：
- **P1-1**（平台概览补 `@SaCheckRole("SUPER_ADMIN")` 或平台守卫）
- **P1-2**（`grant/revoke/generate/status` 收敛租户作用域；`grant` 建议限 SUPER_ADMIN）——请先以角色分配证据澄清「`admin` 是否租户角色」；若成立，按计费致命缺陷优先处理
- **P2-1**（确认 `BusinessException(String)` 默认码，未 400 则 generate 补齐；可与 P2-8 一并闭环）
- **P2-4**（确认唯一约束与 PG abort；改 PG upsert 或 REQUIRES_NEW）——定级取决于并发激活是否属真实场景

**建议修（不阻断）**：P2-2（熵判定+启动炸弹）、P2-3（确认框竞态）、P3-3（激活不降级）、P3-1/P3-2/P3-4/5/6。

租户绑定的**加密面本身是稳的**（签名先于解析、`canConvertToLong`+`asLong` 判定、缺少绑定/跨租户分别 400/403），签名字段篡改不可达；本轮真正需要收口的是**签名之上的 API 授权作用域**（P1-1/P1-2），而非 payload 本身。