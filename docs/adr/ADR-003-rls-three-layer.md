# ADR-003：站点隔离三层纵深（Sa-Token 全量鉴权 + 应用过滤 + PG RLS 兜底）

- 状态：**第 3 层 RLS 已退役（V17）**；现行有效的是第 1/2 层 + 11-16 引入的 MyBatis 租户行级插件（第二道应用防线）
- 日期：2026-10-30
- 退役日期：2026-11-22（走查核销，见 TECH-DEBT:110）
- 决策人：架构演进（PLAN-TOP-TIER M4）

> **现状声明（2026-11-22）**：本文第 3 层描述的 PG RLS 策略已由 `V17__remove_unused_rls.sql` 摘除——
> 策略依赖的 `app.current_site_id` 会话变量全库从未设置，策略从未过滤过任何一行，属于"虚假安全感"。
> 当前实际防线为：①接口层 Sa-Token 全量鉴权（有效）；②应用层 TenantContext + assertSiteVisible（有效）；
> ③MyBatis-Plus TenantLineInnerInterceptor 行级插件（11-16 新增，需 JdbcTemplate 直查走查补齐）。
> 下文关于 RLS 的设计与备选方案仅作历史记录，不代表现行架构。

## 背景

原 Sa-Token 配置 `new SaInterceptor()` 默认 isAnnotation=true，只拦截
`@SaCheck*` 注解方法——无注解端点全部匿名放行（P0 漏洞）。站点数据隔离
只有应用层 `TenantContext` 过滤（漏一条 SQL 就漏一层防线）。

## 决策

三层纵深，每层独立可验证：

1. **接口层**：`SaInterceptor` 传 `handler -> StpUtil.checkLogin()` 全量鉴权，
   匿名白名单显式枚举（仅设备认证回调）；`AnonymousAccessIT` 防回归。
2. **应用层**：`TenantContext` 可见站点集合贯穿 Service/SQL，
   `SiteIsolationIT` 等三验证面闭环。
3. **数据库层**：`device_telemetry` RLS（V8）——`app.current_site_id` 会话变量
   策略 + BEFORE INSERT 触发器按 SN 反填 site_id；应用账号非超级用户前提
   （PG 超级用户绕过 RLS，`RlsIsolationIT` 用 SET ROLE 实证策略生效）。

## 后果

- 正面：单层失守（漏注解/漏过滤/直连库）不等于数据泄漏；RLS 是兜底
  而非主防线，应用层过滤继续承担日常正确性。
- 负面：RLS 会话变量当前未按请求注入（池化连接下性能成本 > 收益，
  应用层已闭环）；多实例/独立查询服务接入时须启用事务级 `set_config`
  （触发条件见 TECH-DEBT）。
- 中性：运维约束入部署清单——应用账号必须非超级用户、非表 owner。

## 备选方案

- **前置网关（Spring Cloud Gateway/Envoy）统一鉴权**：单体部署下多一跳
  网络与运维面，零隔离收益，YAGNI 否决；拆服务时随 ADR-005 重评。
- **只做应用层**：单层防线，任何一条新 SQL 忘带租户过滤即裸奔，否决。
