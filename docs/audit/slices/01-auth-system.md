# 切片1：系统权限/认证/平台管理 全量走查报告

> 范围：backend `com/energy/system/**`（controller/service/entity/dto/mapper/aop/config）、`com/energy/common/filter`、`com/energy/common/context`、`com/energy/common/config`（Sa-Token/租户/模块拦截）、`com/energy/common/spi`、`com/energy/common/exception`+`result`、`com/energy/platform`；前端 `views/admin/**`、`views/login/**`、`views/platform/**`、`stores/user.ts`+`stores/app.ts`、`api/`（auth/role/menu/tenant/license/whiteLabel/userSite/platform/request）、`router/index.ts`；Flyway V1/V2/V20/V21/V34/V45/V48~V54。
> 走查日期：2026-11-05。只读审计，所有证据均为实读。

## 1. 功能清单（用户视角）

1. 登录/登出：账号密码登录（BCrypt 校验、失败限流防撞库），登出销毁会话。
2. 会话自愈：刷新页面后 token 仍在但快照残缺时，经 `/auth/me` 重建角色/模块/菜单快照。
3. 个人中心：修改自己密码（验原密码）、更新昵称/手机号/邮箱。
4. 用户管理（平台全视角 `/admin/users`→`/api/system/users`）：分页/搜索、新增（BCrypt 初始密码）、修改（含重置密码/启停用）、逻辑删除、用户级菜单覆盖设置。
5. 用户管理（租户自服务 `/org/users`→`/api/org/users`）：同上但强制本租户、不可动平台账号 admin、不可绑平台全局角色。
6. 角色管理（平台侧 `/api/system/roles`）：读放宽到 SUPER_ADMIN|admin，写仅 SUPER_ADMIN（防租户 admin 自建角色自提权）；角色-菜单全量分配。
7. 角色管理（租户侧 `/api/org/roles`）：本租户 TENANT 作用域角色 CRUD + 分配菜单，平台全局角色只读不可改删。
8. 菜单管理（`/admin/menus`→`/api/system/menus`）：菜单树查询、平台侧菜单 CRUD（C 菜单路径须登记 ModuleCatalog、路径唯一、有子禁删）。
9. 我的菜单：`/api/system/users/me/menus`（可见路径集，路由守卫用）与 `/menu-tree`（侧边栏渲染树，授权过期的菜单带 locked 标记）。
10. 租户/客户管理（`/platform/tenants`→`/api/tenants`，仅 SUPER_ADMIN）：客户列表（站点数/模块数/管理员/白标名）、开通向导（租户+admin 角色+管理员账号+免费模块+勾选付费模块+白标，单事务）、客户信息更新、代配白标。
11. 模块授权（`/api/licenses`）：模块目录、租户授权状态（本租户或超管）、签发 HMAC 激活码（绑租户、premium 限定、≤5 年）、租户自助激活（验签+归属+有效期，PG upsert 不缩短既有授权）、免费模块直接开通、付费模块吊销（均仅 SUPER_ADMIN，变更即时失效缓存）。
12. 白标配置：登录态读写本租户白标（写限 admin 角色）、登录页公开只读；租户模块过期时菜单锁定提示续费。
13. 操作日志：`@OpLog` AOP 异步落库（敏感字段脱敏）+ 管理页分页查询（超管/平台侧）。
14. 平台运营概览（`/platform`→`/api/platform/overview`，仅 SUPER_ADMIN）：租户/站点/设备统计、30 天内到期+已过期授权提醒、租户开通全景、全平台最近告警。
15. 横切：Sa-Token 全量 `/api/**` 登录拦截（显式 auth 函数，防注解缺失匿名放行）；租户模块门禁拦截器（纯平台接口对客户租户 403、过期/未开通文案区分）；站点级数据隔离（会话存储 visibleSiteIds，`assertSiteVisible` 守卫）；XSS 参数转义过滤器；TraceId 响应头回写。

## 2. 端点清单

统一返回 `Result{code(0=成功/200 兼容),message,data}`，HTTP 状态恒 200（业务码在 body）。登录校验：`SaTokenConfigure` 对 `/api/**` 全量 checkLogin（白名单 ANON 除外）；模块校验：`TenantModuleInterceptor`+`ModuleAccessRules`。

### 2.1 认证 AuthController（`/api/auth`，无角色注解）
| 方法 路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|
| POST /api/auth/login | 匿名(ANON) | `LoginReq{username @NotBlank, password @NotBlank}` | `LoginVO{token, user:CurrentUserVO, permissions:Set, roles:List, modules:List}` | LoginRateLimiter.checkBlocked→SysUserMapper.selectOne→BCrypt.matches→StpUtil.login→VisibleSitesProvider.visibleSiteIds(SPI)→TenantContextHolder.store→ISysUserService.getPerms→SysRoleMapper.selectRoleCodesByUserId→TenantModuleProvider.enabledModules(SPI) |
| POST /api/auth/logout | 登录 | - | void | StpUtil.logout→TenantContext.clear |
| GET /api/auth/me | 登录 | - | `CurrentUserVO{id,username,nickname,phone(脱敏),email,tenantId,roles,modules}` | selectById→selectRoleCodesByUserId→scopedModules |
| POST /api/auth/password | 登录 | `ChangePasswordReq{oldPassword @NotBlank, newPassword @NotBlank @Size(6,64)}` | void | BCrypt 验旧→encode 新→updateById |
| PUT /api/auth/profile | 登录 | `ProfileUpdateReq{nickname?,phone?,email?}`（全空直接返回） | void | updateById(null 字段不更新) |

### 2.2 用户 SystemUserController（`/api/system/users`，类级 `@SaCheckRole(SUPER_ADMIN|admin OR)`，模块门 admin）
| 方法 路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|
| GET `` | 类级 | pageNum=1,pageSize=10,username?,nickname?,phone? | `Page<UserVO{...,roleIds,menuIds,tenantName,phone 脱敏}>` | pageUsers：Wrapper(deleted 自动过滤)+分页→roleIdsByUserIds 批量→JdbcTemplate 全量 sys_tenant 映射 |
| POST `` | 类级+@OpLog | `@Valid UserSaveReq{id?,username @NotBlank,nickname?,phone?,email?,password?,status?,roleIds?,menuIds?,tenantId?}` | void | saveUser @Transactional：查重→encode→insert→replaceRoles |
| PUT `/{id}` | 类级+@OpLog | `@Valid UserSaveReq`（id 取 path） | void | updateUser @Transactional：assertUserMutable→updateById→replaceRoles(可选) |
| DELETE `/{id}` | 类级+@OpLog | id | void | deleteUser @Transactional：assertUserMutable→逻辑删→物理删 sys_user_role |
| PUT `/{id}/menus` | 类级+@OpLog | `AssignMenusReq{menuIds}`（**无 @Valid**） | void | setUserMenus @Transactional：显式 SET menu_ids（空=清覆盖） |

### 2.3 用户（租户侧）OrgUserController（`/api/org/users`，类级 `@SaCheckRole(SUPER_ADMIN|admin OR)`，模块门 admin|asset）
同上五端点；差异：GET 无 phone 参数；**POST 有 @Valid；PUT `/{id}` 无 @Valid（OrgUserController.java:55）；全部无 @OpLog**。服务层分流：非超管强制 tenantId=本租户、`assertUserMutable` 禁改平台账号、`replaceRoles` 仅允许 TENANT 作用域角色。

### 2.4 角色 SystemRoleController（`/api/system/roles`）
| 方法 路径 | 权限 | 入参 | 返回 | 调用链 |
|---|---|---|---|---|
| GET `` | `@SaCheckRole(SUPER_ADMIN\|admin)` | pageNum,pageSize,name? | `Page<RoleVO{...,tenantId,tenantName}>` | pageRoles（租户视角 scope=TENANT+本租户） |
| POST `` | `@SaCheckRole(SUPER_ADMIN)`+@OpLog | `@Valid RoleSaveReq{id?,code @NotBlank,name @NotBlank,remark?}` | void | saveRole（新建超管侧 scope/tenantId 不设） |
| PUT `/{id}` | `@SaCheckRole(SUPER_ADMIN)`+@OpLog | `@Valid RoleSaveReq` | void | saveRole 更新分支：assertRoleMutable+code 锁定为库值 |
| DELETE `/{id}` | `@SaCheckRole(SUPER_ADMIN)`+@OpLog | id | void | deleteRole @Transactional：逻辑删+删 sys_role_menu |
| POST `/{id}/menus` | `@SaCheckRole(SUPER_ADMIN)`+@OpLog | `@Valid AssignMenusReq{menuIds @NotNull}` | void | assignMenus @Transactional：全量覆盖（循环 insert） |
| GET `/{id}/menus` | `@SaCheckRole(SUPER_ADMIN\|admin)` | id | `List<Long>` | getMenuIds |

### 2.5 角色（租户侧）OrgRoleController（`/api/org/roles`，类级 `@SaCheckRole(SUPER_ADMIN|admin OR)`）
七端点同 2.4；**POST/PUT 无 @Valid（OrgRoleController.java:49,56）**；新建强制 scope=TENANT、tenantId=本租户、禁用保留码 SUPER_ADMIN；更新锁定 code。

### 2.6 菜单 SystemMenuController（`/api/system/menus`，类级 `@SaCheckRole(SUPER_ADMIN|admin OR)`；写方法另加 `@SaCheckRole(SUPER_ADMIN)`）
| 方法 路径 | 入参 | 返回 | 说明 |
|---|---|---|---|
| GET `` | - | `List<MenuVO>`（全量树） | tree() |
| POST `` | `SysMenu`（**直接实体，无 @Valid**） | MenuVO | create：父存在/类型 M|C|F/名称必填/C 必 path+唯一+ModuleCatalog 已登记 |
| PUT `/{id}` | `SysMenu` | MenuVO | update：C 改 path 时唯一性+登记校验，null 不更新 |
| DELETE `/{id}` | id | void | deleteMenu：有子拒绝，先删 sys_role_menu 再删 |

### 2.7 我的菜单 MeMenuController（`/api/system/users/me`，登录即可）
- GET `/menus` → `List<String>`：visibleMenuPaths（租户模块 ∩ 用户覆盖/角色菜单 ∩ 管理面/管理员面裁剪）。
- GET `/menu-tree` → `List<MenuVO>`：visibleMenuTree（M/C 两级、过期模块 locked 标记、超管只保留菜单 1/78/5 及 5 的子树）。

### 2.8 租户 TenantController（`/api/tenants`，类级 `@SaCheckRole(SUPER_ADMIN)`，模块门 admin）
| 方法 路径 | 入参 | 返回 | 调用链 |
|---|---|---|---|
| GET `` | - | `List<TenantVO{id,name,contact,phone,status,createTime,siteCount,moduleCount,adminUsername,whiteLabelName}>` | JdbcTemplate 单 SQL（子查询计数） |
| POST `` @OpLog | `@Valid CreateTenantReq{name @NotBlank,contact?,phone?,username @NotBlank,nickname?,password @NotBlank @Size(min=6),modules?,expiry?,whiteLabel?}` | Long(租户ID) | createTenant @Transactional：查重用户名→插 sys_tenant→插 admin 角色(TENANT)→saveUser→免费模块 upsertGrantRaw→付费模块 upsertGrantRaw→白标 |
| PUT `/{id}` @OpLog | `Map<String,Object>{name?,contact?,phone?,status?}` | void | updateTenant（null 置空语义失效，见 P3-7） |
| PUT `/{id}/white-label` @OpLog | `@Valid WhiteLabelUpdateReq{systemName @NotBlank,logoUrl?,loginBgUrl?,faviconUrl?}` | void | requireTenant→whiteLabelService.update |

### 2.9 模块授权 TenantLicenseController（`/api/licenses`，类级 `@SaCheckRole(SUPER_ADMIN|admin OR)`）
| 方法 路径 | 权限 | 入参 | 返回 | 说明 |
|---|---|---|---|---|
| GET `/catalog` | 类级 | - | `List<ModuleDef{code,name,tier,group}>` | tenantVisible（隐藏 admin 码） |
| GET `/status/{tenantId}` | 类级+服务内校验(本租户或超管，403) | - | `List<Map{code,name,tier,group,granted,expired,expiresAt}>` | status：一次拉全行内存组装 |
| POST `/generate` | `@SaCheckRole(SUPER_ADMIN)`+@OpLog | `Map{tenantId,modules[1..20],expiry?}`（手写校验 400） | `{code}` | generate：premium 校验→EMSL1.payload.HMAC-SHA256(前16B) 码 |
| POST `/activate/{tenantId}` | 类级+服务内校验(本租户或超管) @OpLog | `Map{code}` | `{activated,expiresAt}` | activate @Transactional：验签(MessageDigest.isEqual)→验归属→验期→逐模块 upsertGrant(GREATEST 保留长授权)→invalidate |
| POST `/grant` | `@SaCheckRole(SUPER_ADMIN)`+@OpLog | `Map{tenantId,module,expiry?}` | void | grant：仅 FREE 模块（premium 拒 400）→upsertGrantRaw→invalidate |
| POST `/revoke` | `@SaCheckRole(SUPER_ADMIN)`+@OpLog | `Map{tenantId,module}` | void | revoke：FREE 拒吊销→enabled=0,expires_at=null→invalidate |

### 2.10 白标 WhiteLabelController
| 方法 路径 | 权限 | 返回 | 说明 |
|---|---|---|---|
| GET `/api/white-label` | 登录（模块门 admin） | WhiteLabelVO | 本租户配置，无行时默认「源枢能源管理平台」 |
| PUT `/api/white-label` | `@SaCheckRole(SUPER_ADMIN\|admin)`+@OpLog | void | find-then-insert/update 全量覆盖 |
| GET `/api/white-label/public` | 匿名(ANON) | WhiteLabelVO | 兜底租户 1（currentTenantId 空→1） |

### 2.11 操作日志 OperationLogController（`/api/operation-logs`，类级 `@SaCheckRole(SUPER_ADMIN|admin OR)`，模块门 admin）
- GET ``：username(模糊)?、module(等值)?、page=1、size=20 → `Page<SysOperationLog>`，按 id 倒序。

### 2.12 平台概览 PlatformOverviewController（`/api/platform`，类级 `@SaCheckRole(SUPER_ADMIN)`，模块门 admin）
- GET `/overview` → Map：tenantCount/siteCount/deviceCount/deviceOnline/alertActive 五次 COUNT；licenseExpiring（30 天内到期+已过期，LIMIT 100，跨租户 tenant_id 明细）；tenants 全景（sys_tenant 主表+sys_user 兜底+site 计数+tenant_module 明细）；recentAlerts（最近 10 条 active，全租户）。只读 JdbcTemplate 直查 site/device_instance/alert_record（跨切片表）。

### 2.13 横切组件（common）
- `SaTokenConfigure`（SaTokenConfigure.java:53-66）：SaInterceptor(显式 `handler->StpUtil.checkLogin()`)→TenantContextInterceptor→TenantModuleInterceptor，链序固定；ANON 白名单见 18-34 行（login、white-label/public、device-auth×3、devices/telemetry、swagger 系）。
- `TenantContextInterceptor`（preHandle 恢复 ThreadLocal，afterCompletion 清理防串号线程）。
- `TenantModuleInterceptor`：OPTIONS 放行；`required=={admin}` 且非超管→403「平台管理功能仅平台方可用」（纯平台门）；enabled 命中→放行；expired→403 续费文案；未开通→403。
- `ModuleAccessRules`：声明式规则表（首条命中），pub=跳过模块校验但仍登录；启动期 `ModuleCoverageValidator` fail-fast 校验全端点覆盖。
- `TenantContextHolder`：tenantId/visibleSiteIds 存 Sa-Token 会话（超管不写站点键=缺键即超管），`isSuperAdmin()`=hasRole("SUPER_ADMIN")、`isAdmin()`=hasRole("admin")，fail-closed。
- `LoginRateLimiter`：Redis `login:fail:{username}` 60s 窗口 5 次，fail-open。
- `OpLogAspect`：`@Around("@annotation(opLog)")`，请求线程组装（user/tenant/ip/cost/params 脱敏 password/code），单线程池异步落库（队列 1000，DiscardOldestPolicy），异常照记并重抛。
- `XssFilter`（@Order HIGHEST+1）：仅转义 parameter（body/multipart 跳过）；`TraceIdFilter`（+2）：X-Trace-Id 透传/生成 8 位短 ID，头合法性校验。
- `GlobalExceptionHandler`：BusinessException/NotLogin(401)/NotPermission(403)/SecurityException 站点越权(403)/NotRole(403)/校验失败(400)/类型不匹配(400)/缺参(400)/JSON 不可读(400)/兜底 500（客户端断连降级 warn 返回 null）。
- SPI：`VisibleSitesProvider`（site 实现，登录时算可见站点）、`TenantModuleProvider`（system 实现，60s TTL 进程内缓存+invalidate）、`DeviceKeyAdmin`/`DeviceKeyVerifier`（设备密钥，接口仅声明，实现在 iot，本切片只读接口定义）。

## 3. 核心业务逻辑

### 3.1 登录（AuthServiceImpl.java:72-114）
1) 限流前置检查（≥5 次失败直接拒）；2) 查 sys_user（逻辑删自动过滤）→BCrypt.matches，失败记数并抛「用户名或密码错误」（业务码 500）；3) status==0 拒登；4) `StpUtil.login(id)`（Sa-Token uuid token，timeout=86400s，is-concurrent=true 多端并存）；5) 可见站点 SPI 计算一次写入 Sa-Token 会话（跨请求免查库）；6) ThreadLocal 写入 TenantContext；7) 权限码=getPerms（username=admin 全量菜单 perm；否则 user_role→role_menu→menu.perm 并集）；8) roles=selectRoleCodesByUserId；9) modules=enabledModules 过期降级同拦截器口径，非超管剔除 `admin` 模块（双角色后台分离，菜单/拦截器/modules 三层一致）。事务边界：无（单查询+会话写）。登出：StpUtil.logout+TenantContext.clear。

### 3.2 会话恢复与上下文（每请求）
TenantContextInterceptor.preHandle 从会话恢复 tenantId/userId/visibleSiteIds 进 ThreadLocal，afterCompletion 清理。`TenantModuleInterceptor` 在其后：纯 admin 门（required 恰为 {admin}）对非超管 403；按 `ModuleAccessRules` 声明顺序首条命中取 anyOf，enabled 含任一即放行，曾开通已过期提示续费。fail-closed：tenantId 缺失按客户侧拒。`TenantModuleProviderImpl` 进程内 60s TTL 缓存（enabled=1 且未过期 / enabled=1 已过期 两集合），签发/激活/开通/吊销后 `invalidate` 立即生效。

### 3.3 用户 CRUD 与越权防线（SysUserServiceImpl.java:114-191,294-332）
- saveUser @Transactional：用户名全局查重（check-then-insert，唯一索引兜底）→ 密码仅校验非空 → encode BCrypt → menuIds 非空存逗号串覆盖 → 非超管强制 tenantId=本租户（超管未传默认 1）→ replaceRoles 全量替换绑定。
- replaceRoles 越权防线：非超管逐一 `selectById` 校验角色 scope=TENANT，否则 403「无权绑定平台全局角色」。
- updateUser/deleteUser：`assertUserMutable`——非超管仅本租户（跨租户 404 防探测）且不得动 username=admin 平台账号（403）。删除=逻辑删+物理删绑定。
- setUserMenus @Transactional：空=显式 SET NULL 恢复继承角色（LambdaUpdateWrapper 绕过 NOT_NULL 策略）。

### 3.4 角色/菜单模型（SysRoleServiceImpl、SysMenuServiceImpl）
- 角色 scope：PLATFORM（平台全局，仅平台侧维护/可绑）vs TENANT（租户私有）。租户建角色强制 TENANT+本租户、禁用 SUPER_ADMIN 码、更新分支锁定 code（防改码提权）。assertRoleMutable：非超管动 PLATFORM 或他租户角色→404。
- 菜单树：M 目录/C 菜单/F 按钮三级；C 菜单 path 唯一且须登记 ModuleCatalog（单一注册表，防双表漂移）；删除自底向上。
- visibleMenuPaths（SysMenuServiceImpl.java:170-254）：①租户模块天花板（无模块行=未裁剪全放开，防新租户锁死）②非超管剔除平台面（/platform、/admin/、/system/、/wizard/ 前缀）③非管理员剔除组织管理面（/org/、/compute/points）④超管不受角色分配裁剪；非超管无任何角色分配=继承模块全量，有分配=交集。
- visibleMenuTree（269-372）：过期模块（enabled=1 且 expires_at≤now）菜单保留显示并打 locked（区别于未开通=不下发）；沿父链补祖先；超管硬编码保留菜单 1（首页目录）/78（平台概览）/5（系统管理及子孙）。

### 3.5 租户开通与模块授权（TenantService.java:91-167、LicenseService.java）
- createTenant 单事务六步：租户主表→admin 角色(TENANT)→管理员账号（复用 saveUser，BCrypt）→FREE 模块逐个 upsertGrantRaw(永久)→勾选 premium upsertGrantRaw(统一到期日 当日 23:59:59)→白标（systemName 缺省客户名，logo 缺省 /logo.png）。
- 激活码：`EMSL1.base64url(JSON{tenantId,modules,expiry}).base64url(HMAC-SHA256 前 16 字节)`；secret 未配置=启动随机（重启作废未激活码），配置须 ≥32 字符 fail-fast。activate：验签（恒时比较）→验租户归属（缺绑定/他租户/过期分文案 400/403/400）→逐模块 PG `ON CONFLICT DO UPDATE` upsert（GREATEST 不缩短已有长授权、CASE 保永久）→invalidate。grant 仅 FREE（premium 必须走签发-激活，杜绝平台侧绕过付费）；revoke 仅 premium。

### 3.6 审计 AOP（OpLogAspect.java:84-148）
请求线程内组装（避免异步上下文丢失）：tenantId（空兜 1）、module/action（失败追加「（失败）」）、method 全名、params（递归 Map/List 脱敏 password/oldPassword/newPassword/code，POJO 先 convertValue 成 Map；超 2000 截断）、XFF 首段 IP、cost、userId/username。落库走单线程守护线程池，业务异常不影响。

### 3.7 定时任务/事件流
本切片无 @Scheduled、无 MQTT/Kafka/WebSocket 通道（实时 SSE `/api/realtime/stream`、MQTT、Kafka 均属其他切片；本切片仅为它们提供登录/模块/租户门禁）。

### 3.8 前端路由守卫（router/index.ts:426-468）
public 放行→无 token 跳登录（带 redirect）→快照残缺时 `initSession()` 经 /auth/me 重建→`syncDynamicMenus` 注册 sys_menu.component 动态路由→locked 路径直访拦截提示续费→`canAccess`（roles→superOnly→module 快照→menuPaths 子集）不过则按原因提示并落 `fallbackRoute`（第一个可访问页，防死循环）→全不可访问落 404。登出时 `resetDynamicRoutes()` 防跨账号继承动态路由。

## 4. 数据流

### 4.1 典型链路（页面→api→controller→service→mapper→表）
- 登录：`views/login/Login.vue` → `stores/user.ts login()` → `api/auth.ts` POST `/auth/login` → AuthController → AuthServiceImpl → SysUserMapper/sys_user；VisibleSitesProvider(site 模块 user_site)；SysRoleMapper/sys_role；TenantModuleProvider→TenantModuleMapper/tenant_module。token 存 localStorage `ems_token`，快照存 `ems_user`/`ems_menu_paths`/`ems_menu_tree`。
- 用户管理：`views/admin/Users.vue`（isOrg 分流 `/org`|`/system`）→ request.get/post/put/delete `/users...` → Org/SystemUserController → SysUserServiceImpl → SysUserMapper/sys_user、SysUserRoleMapper/sys_user_role、SysRoleMapper/sys_role、JdbcTemplate/sys_tenant。
- 角色菜单：`views/admin/Roles.vue` → `api/role.ts` `/roles...`、`/system/menus` → SystemRoleController → SysRoleServiceImpl → sys_role、sys_role_menu；菜单树 SysMenuServiceImpl → sys_menu。
- 我的菜单：`stores/user.ts loadMyMenus/loadMyMenuTree` → `api/role.ts` `/system/users/me/menus|menu-tree` → MeMenuController → SysMenuServiceImpl → tenant_module、sys_user(menu_ids)、sys_user_role、sys_role_menu、sys_menu。BasicLayout.vue 侧边栏按 menuTree 渲染（el-menu router 模式），路由守卫按 menuPaths 裁剪。
- 客户开通：`views/platform/Tenants.vue` → `api/tenant.ts` `/tenants...` → TenantController → TenantService → sys_tenant、sys_role、sys_user(+sys_user_role)、tenant_module、sys_white_label。
- 模块授权：`views/admin/Licenses.vue`、`platform/components/ModuleDrawer.vue`、`platform/Overview.vue` → `api/license.ts` `/licenses/*` → TenantLicenseController → LicenseService → TenantModuleMapper/tenant_module（upsertGrant/upsertGrantRaw）；目录来自 ModuleCatalog（代码注册表，非 DB）。
- 操作日志：`views/admin/OperationLogs.vue` → GET `/operation-logs` → OperationLogController → SysOperationLogServiceImpl → sys_operation_log（写入侧：各 Controller @OpLog → OpLogAspect）。
- 平台概览：`views/platform/Overview.vue` → `api/platform.ts` GET `/platform/overview` → PlatformOverviewController → JdbcTemplate → sys_tenant、site、device_instance、alert_record、tenant_module、sys_user。
- 白标：Login.vue/stores/app.ts → `api/site.ts getPublicWhiteLabel` GET `/white-label/public`（匿名）；WhiteLabel.vue → `api/whiteLabel.ts` GET/PUT `/white-label` → WhiteLabelController → SysWhiteLabelServiceImpl → sys_white_label。
- 用户站点绑定：`views/admin/UserSites.vue` → `api/userSite.ts` GET/POST `/users/{id}/sites`（UserSiteController 属 site 切片）→ user_site。

### 4.2 DB 表清单（本切片涉及）
sys_user、sys_role、sys_user_role、sys_menu、sys_role_menu、sys_tenant、sys_white_label、sys_operation_log、tenant_module、user_site（SPI 经 site 模块）；平台概览只读 site、device_instance、alert_record。
相关迁移：V1（基线 DDL，sys_user.username 全局 UNIQUE、sys_white_label 无唯一索引）、V2（admin/admin123 超管+白标+产品模板+电价种子）、V20（菜单树种子 ID 1~159+SUPER_ADMIN 全量绑定+序列推 1000）、V21（全库序列校准 DO $$）、V34（软删表唯一约束改部分索引，不含 sys_user）、V45（sys_role.scope + 序列校准）、V48（sys_tenant 主表+客户管理菜单 62，删白标菜单 60）、V49（菜单更名模块授权）、V50（用户/角色/站点绑定收敛 org 域，删菜单 55/56/57 路径行）、V51（平台侧运营菜单回归：/admin/users、/admin/roles、/admin/menus）、V52/V53（告警/电价模板列+菜单）、V54（sys_user.menu_ids 用户级菜单覆盖）。
MQTT/Kafka/WebSocket：本切片无。

## 5. 问题清单

> [P0] 致命 [P1] 严重 [P2] 一般 [P3] 轻微。P0 未发现。

### P1（严重）
1. **[P1] 软删用户同名无法重建，且报 500**：`sys_user.username` 全局 UNIQUE（db/migration/V1__init_schema.sql:10）+ 全局逻辑删除（application.yml:27-31）。`saveUser` 查重用 Wrapper（自动过滤 deleted=1，SysUserServiceImpl.java:117-121）→ 通过校验后 INSERT 撞唯一索引 → DuplicateKeyException → 全局兜底 500「系统内部错误」。删除用户后其用户名永久占用且无友好提示。`TenantService.createTenant` 同 pattern（TenantService.java:102-106）。V34 只修了 one_line_diagram/report_template/emission_factor 三表。影响：删除重建是常规运维路径，必踩。建议：username 唯一索引改部分索引 `WHERE deleted=0`（同 V34），或查重计数包含软删行给出明确文案。
2. **[P1] 超管侧边栏死链：3 个菜单指向不存在的前端路由**：sys_menu 种子含 `/admin/sites`（V20__menu_seed.sql:19）、`/admin/devices`（:20）、`/wizard/device`（:54），前端静态路由只有 `asset/sites`、`asset/devices`、`asset/wizard`（frontend/src/router/index.ts:88-97,271-274），无 /admin/sites、/admin/devices、/wizard/device 路由；BasicLayout 侧边栏按服务端 menuTree 渲染且 el-menu 开 `router` 模式（frontend/src/layouts/BasicLayout.vue:8,202-232），超管菜单树保留系统管理全组（SysMenuServiceImpl.java:328-345 keep=5 及子孙）→ 点击「站点管理/设备列表/设备接入向导」直达 NotFound 页。影响：平台核心代管入口不可用。建议：路由补 /admin/* 别名或迁移菜单 path 对齐现有路由（同 V42 的 UPDATE 做法）。
3. **[P1] 默认超管弱口令且无首登强制改密**：`admin/admin123` BCrypt 种子（db/migration/V2__seed_data.sql:5-8），注释「首次登录后请修改」仅是约定；全代码无首登改密强制逻辑、无密码复杂度校验入口（changePassword 仅长度≥6，AuthServiceImpl.java:148-150）。生产环境未改即等于公开后门。建议：首登强制改密或启动时检测默认口令告警/拒绝。

### P2（一般）
1. **[P2] org 域写端点缺 @Valid**：`OrgUserController.update`（backend/src/main/java/com/energy/system/controller/OrgUserController.java:55）无 @Valid；`OrgRoleController.create/update`（backend/src/main/java/com/energy/system/controller/OrgRoleController.java:49,56）无 @Valid → 空用户名/空角色码可直传服务层入库（saveUser 仅校验密码非空，SysUserServiceImpl.java:122-124），产生不可登录的脏账号/空码角色。建议：补 @Valid 并在服务层兜底 hasText(username/code)。
2. **[P2] 停用/删除用户后已有会话不失效**：updateUser 置 status=0 或 deleteUser 仅改库（SysUserServiceImpl.java:164-166,181-191），无 `StpUtil.kickout/logout`；token 有效期 86400s（application.yml:37）→ 被停用/删除用户最长 24h 内仍持有效 token 访问全部已授权接口。建议：状态变更/删除时按 loginId 踢会话。
3. **[P2] 新建用户密码无最小长度/复杂度约束**：`saveUser` 仅判非空（SysUserServiceImpl.java:122-124），`UserSaveReq.password` 无 @Size（dto/UserSaveReq.java）；而 ChangePasswordReq @Size(6,64)、CreateTenantReq @Size(min=6)（dto/ChangePasswordReq.java:20、CreateTenantReq.java:34）。前端 Users.vue:218-221 亦仅非空。→ 平台/租户管理员可创建 1 位密码账号。建议：UserSaveReq.password @Size(min=6)（仅创建时强制）。
4. **[P2] sys_white_label 无 tenant_id 唯一约束 + find-then-insert 竞态**：表 DDL 无 UNIQUE（V1__init_schema.sql:73-80），`SysWhiteLabelServiceImpl.update` 先 `find`(selectOne) 再 insert（SysWhiteLabelServiceImpl.java:44-55）；并发初始化可插入两行，此后 selectOne 抛 TooManyResultsException → 全部白标接口（含登录页匿名 /api/white-label/public）500、登录页白标加载失败。建议：加 `UNIQUE(tenant_id)`（或部分索引）+ upsert。
5. **[P2] 平台代配白标不回填，保存即覆盖丢配置**：`Tenants.vue openWhiteLabel` 仅回填 systemName，loginBgUrl/faviconUrl 硬置空（frontend/src/views/platform/Tenants.vue:278-285），提交后 `applyUpdate` 全量覆盖（SysWhiteLabelServiceImpl.java:75-80）→ 已配置的登录背景/图标被静默清空。建议：打开抽屉先 GET 租户白标回填（或后端提供按租户读接口）。
6. **[P2] 租户侧用户/角色管理全端点无审计注解**：OrgUserController、OrgRoleController 所有写端点均无 @OpLog（OrgUserController.java:47-77、OrgRoleController.java:48-74），租户管理员增删用户/改角色/改菜单分配不留任何 sys_operation_log 记录；平台侧同操作有审计。影响：客户侧越权/误操作不可追溯。建议：补 @OpLog（租户日志可与平台日志同表，靠 tenant_id 分流）。
7. **[P2] 角色码仅封 SUPER_ADMIN，可重复/可建「admin」副本**：DB 无 (code[,tenant]) 唯一约束（V1__init_schema.sql:22-31），`saveRole` 新建仅校验 SUPER_ADMIN 保留码（SysRoleServiceImpl.java:89-98）→ 租户管理员可再建 code=`admin` 角色（isAdmin()=hasRole("admin") 按 code 判定，TenantContextHolder.java:117-123），造成角色码歧义、越权判定混淆（可把普通用户批量提升为「租户管理员」语义）。建议：保留码集合扩至 admin（或按租户唯一约束+保留码表）。

### P3（轻微）
1. **[P3] 分页内全表拉 sys_tenant 建映射**：pageUsers（SysUserServiceImpl.java:90-98）、pageRoles（SysRoleServiceImpl.java:57-65）每次分页 `SELECT id,name FROM sys_tenant` 全量；replaceRoles/assignMenus 循环单条 insert/查询（SysUserServiceImpl.java:304-315、SysRoleServiceImpl.java:138-143）。量级小，暂可接受，建议 IN 批查+批量 insert。
2. **[P3] 审计 IP 取 X-Forwarded-For 首段可伪造**：OpLogAspect.resolveIp（OpLogAspect.java:213-225）未信任网关校验，客户端可伪造审计 IP；日志队列满 DiscardOldestPolicy 静默丢弃（:49-59）；登录失败业务码 500（BusinessException.java:19-21，前端仅 toast 不区分）。
3. **[P3] 登录限流仅按用户名，可被恶意锁号**：LoginRateLimiter.checkBlocked（LoginRateLimiter.java:49-57）对任意已知用户名 60s 内发 5 次失败即可持续拒绝受害者登录（无 IP 维度/验证码）；fail-open 设计（Redis 挂时限流失效）已注释声明，属可用性取舍。
4. **[P3] 超管菜单树硬编码菜单 ID 1/78/5**：SysMenuServiceImpl.java:330-332；种子 ID 变更即静默失效（V20 固定 ID 段目前一致）。建议改按 path 常量查找。
5. **[P3] V51/V52/V53 注释声称「flyway.target=47 手动应用」与现行配置矛盾**：application-dev.yml:21-24、application-prod.yml:12-14 均未设 target（默认全部执行）。若历史上真以 target=47 部署，存量库与全新库菜单状态不一致；注释误导运维。建议：修正注释并核对存量环境 flyway_schema_history。
6. **[P3] token/用户快照存 localStorage**：frontend/src/api/request.ts:11（ems_token）、stores/user.ts:31-33；XSS 成功即可窃取 token（XssFilter 只挡参数回显，不挡存储型 body 注入）。常规 SPA 取舍，建议敏感部署加 HttpOnly Cookie 方案评估。
7. **[P3] updateTenant 置空语义失效**：TenantService.java:178-179 将 contact/phone 置 null 后 updateById（NOT_NULL 策略）不更新 → 联系人/电话无法清空；且 PUT /api/tenants/{id} 前端未调用（死端点）。建议：显式 LambdaUpdateWrapper set 或前端对接。
8. **[P3] 租户自助激活码激活无前端入口**：后端 `/api/licenses/status/**`、`/activate/**` 对 dashboard 模块租户放行（ModuleAccessRules.java:141-142），但前端唯一授权页 /admin/licenses 为 admin 模块专属（router/index.ts:100-104），普通租户管理员无 UI 可激活码 → 后端设计的自助激活链路不可达。建议：租户侧补授权页或在功能模块抽屉外露。
9. **[P3] 孤儿路由**：`/system/roles`、`/system/user-sites`（router/index.ts:193-203）对应菜单已被 V50 删除，仅 URL 直达可达；`api/auth.ts:31` 注释「/auth/profile 路径不存在」为陈旧注释（后端 /auth/profile 存在，AuthController.java:92）。
10. **[P3] 菜单覆盖/角色-菜单分配未校验 menuId 存在性与归属**：assignMenus/setUsersMenus 直接落任意 ID（SysRoleServiceImpl.java:130-144、SysUserServiceImpl.java:250-262）；脏 ID 只会导致菜单树缺失/继承异常，无安全影响（可见性仍按服务端三层过滤）。建议插入前 `selectBatchIds` 校验。
11. **[P3] 登录态下可见站点集为登录时快照**：TenantContextHolder.java:9-17 会话存储设计；管理员调整 user_site 绑定后，目标用户须重新登录才生效（无会话失效钩子）。属已注释的设计取舍，建议绑定变更时失效相关会话或缩短快照生命周期。
12. **[P3] `sys_operation_log` 无索引**（V1__init_schema.sql:59-71）：查询按 username/module 过滤+id 倒序，数据量增长后全表扫；建议补 (tenant_id, create_time) 或 (module) 索引。

### 前后端契约不一致（单独汇总）
1. **[P1→见 P1-2]** 服务端菜单 path `/admin/sites`、`/admin/devices`、`/wizard/device` 无对应前端路由（V20__menu_seed.sql:19-21,54 ↔ frontend/src/router/index.ts:88-97,271-274）——菜单可见但页面 404。
2. **[P3]** 后端支持租户自助激活（`/api/licenses/activate/{tenantId}` 对 dashboard 模块租户开放，TenantLicenseController.java:74-83），前端无对应租户侧页面（仅 admin 模块专属 Licenses.vue）——功能不可达。
3. **[P3]** `PUT /api/tenants/{id}` 后端存在（TenantController.java:52-57），前端无调用（api/tenant.ts 中 updateTenant 定义但 Tenants.vue 未使用）——死端点。
4. 其余核对一致：`/api/auth/*`、`/api/{system,org}/users*`、`/api/{system,org}/roles*`、`/api/system/menus*`、`/api/system/users/me/{menus,menu-tree}`、`/api/tenants`、`/api/licenses/*`、`/api/white-label*`、`/api/operation-logs`、`/api/platform/overview` 的路径/字段/分页结构（records/total）与前端 api/*.java 调用一一匹配；LoginVO{token,user,permissions,roles,modules} 与 stores/user.ts 消费一致；PageResult records/list 双兼容（request.ts）。
