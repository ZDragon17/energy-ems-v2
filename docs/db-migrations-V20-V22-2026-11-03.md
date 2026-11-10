# V20–V22 迁移：影响范围与回滚方案（2026-11-03）

**状态：仅在本地 dev 库（`.local-pg`）执行过，未进入任何共享/生产环境；未提交、未推送。**
按 AGENTS.md「生产变更」卡点，上线前须人工确认本文的影响范围与回滚方案。

Flyway 随应用启动自动执行，三个版本按序落地。上线前统一做一次备份：

```bash
pg_dump -t sys_menu -t sys_role_menu -t alert_rule --data-only -Fc energy_ems > pre_v20_v22.dump
psql -c "COPY (SELECT schemaname, sequencename, last_value FROM pg_sequences WHERE schemaname='public') TO STDOUT CSV" energy_ems > pre_v21_sequences.csv
```

## 回滚总则（Flyway 10.10，默认配置）

旧版本包里没有 V20–V22 脚本，而 `flyway_schema_history` 里已有这三行 → 旧版本启动时 validate 报
「Detected applied migration not resolved locally」直接起不来。所以**任何回滚都必须先停应用、先处理 history，再启动旧版本**：

1. **推荐：轻量回滚**——停应用 → `DELETE FROM flyway_schema_history WHERE version IN ('20','21','22');` → 启动旧版本。
   数据与列全部保留：旧代码不读菜单可见性、不映射 `sort` 列（`NOT NULL DEFAULT 0`，旧代码插入自动取 0），残留无害；
   日后重新上线新版本时三个脚本会重跑（均幂等），结果一致。
2. **彻底回滚（确需清除数据/列时）**——停应用 → 执行下文各节 SQL（已含删 history 行）→ 启动旧版本。
   不能「先部署旧代码再执行 SQL」（旧版本起不来），也不能「保留新代码只删数据」（见各节后果）。

---

## V20 `menu_seed`：菜单树种子 + 超管全量绑定

| 项 | 内容 |
|---|---|
| 写入 | `sys_menu` 46 行：M 目录 5（id 1–5）、C 页面 23（11、21–24、31–34、41–43、51–61）、F 按钮 18（121–125、131、141–143、151–159）；`sys_role_menu` 为 role_id=1（SUPER_ADMIN）绑定当时全部菜单；`sys_menu` 序列推到 1000 |
| 幂等 | 固定 ID + `ON CONFLICT DO NOTHING`（注：文件头注释写「1~99」，实际 F 段到 159；不改文件，改了会破坏 Flyway 校验和） |
| 行为影响 | 菜单可见 = 租户模块 ∩ 角色菜单；**未分配菜单的角色继承租户全部模块**，存量角色无感。非超管的按钮权限来自 role_menu → menu.perm，上线前 sys_menu 为空、本就无按钮权限，不变 |
| 风险 | 目标库若已有 id 落在上述段的菜单，种子行会被静默跳过 → 树不完整。**上线前预检**：`SELECT id, name, path FROM sys_menu WHERE id <= 159;` 应为空 |
| 验证 | `SELECT type, count(*) FROM sys_menu WHERE id <= 159 GROUP BY type;` → M 5 / C 23 / F 18 |

**彻底回滚（停应用 → 执行 SQL → 启动旧版本）**：严禁保留新代码只删数据，会把所有人锁在门外——
`/api/system/users/me/menus` 在 sys_menu 为空时返回空集，前端路由守卫据此隐藏全部菜单并拦截全部页面（含超管）。

```sql
BEGIN;
-- 先备份管理员上线后做的分配（删除不可逆）
CREATE TABLE sys_role_menu_bak_v20 AS
  SELECT * FROM sys_role_menu WHERE menu_id IN (1,2,3,4,5,11,21,22,23,24,31,32,33,34,41,42,43,51,52,53,54,55,56,57,58,59,60,61,121,122,123,124,125,131,141,142,143,151,152,153,154,155,156,157,158,159);
DELETE FROM sys_role_menu WHERE menu_id IN (SELECT menu_id FROM sys_role_menu_bak_v20);
DELETE FROM sys_menu WHERE id IN (1,2,3,4,5,11,21,22,23,24,31,32,33,34,41,42,43,51,52,53,54,55,56,57,58,59,60,61,121,122,123,124,125,131,141,142,143,151,152,153,154,155,156,157,158,159);
DELETE FROM flyway_schema_history WHERE version = '20';
COMMIT;
-- 序列停在 1000 无害，不回拨
```

## V21 `fix_identity_sequences`：校准全部 identity 序列

| 项 | 内容 |
|---|---|
| 写入 | 仅序列：public 下每个 identity/serial 列 `setval(seq, max(id), true)`，表数据不动 |
| 根因 | V2/V4 等种子用显式 ID 插入，序列停在 1 → 经 API 新建角色/用户/站点撞 `duplicate key (id)=(1)`（存量缺陷，已实测复现并修复） |
| 幂等 | 是 |
| 风险 | ① 若某表尾部行被删过，序列会回拨到当前 max(id)，之后会复用已删除的 ID（对外引用过这些 ID 的场景需留意）；② 执行瞬间若有并发插入存在极小竞态 → 低峰执行 |
| 验证 | 对每张表 `SELECT last_value FROM <seq>` ≥ `SELECT max(id) FROM <table>` |

**回滚：不建议。** 旧序列值本身就是缺陷，回拨会重新引入主键冲突。确需回退时按 `pre_v21_sequences.csv` 逐个 `setval`，
并删除 `flyway_schema_history` 中 version='21'（脚本幂等，重跑无副作用）。

## V22 `alert_rule_sort`：告警规则排序字段

| 项 | 内容 |
|---|---|
| DDL | `ALTER TABLE alert_rule ADD COLUMN IF NOT EXISTS sort INT NOT NULL DEFAULT 0;` + `CREATE INDEX IF NOT EXISTS idx_alert_rule_sort ON alert_rule (tenant_id, sort);` |
| 锁与耗时 | PG 11+ 常量默认值加列只改元数据、不重写表；建索引（非 CONCURRENTLY）期间阻塞 alert_rule 写入。上线前以 `SELECT count(*) FROM alert_rule;` 实测为准：规则通常几十到几百行，毫秒级；若达十万级，改为在 Flyway 事务外手工 `CREATE INDEX CONCURRENTLY` |
| 数据影响 | 存量行 sort=0。按站点过滤的列表与上线前顺序一致（同站点内 id 倒序）；全量列表改为站点规则在前、「全部站点」在后（见下文「顺序唯一事实源」） |
| **随附的行为变更（代码，非 DDL）** | `ThresholdNode` 命中即停，原查询无 ORDER BY（顺序随堆表行序漂移，`TelemetryAlertFlowIT` 注释里记录过该竞争）。现改为确定顺序 `MATCH_ORDER`：**站点规则优先 → 「全部站点」兜底；同范围 sort 升序 → id 倒序**，与告警规则画板自上而下的展示一致 |
| 演示数据上的可见差异 | 宝安站（200）设备 #200：soc < 15 时命中站点规则「soc < 15 重要」，不再命中全局「soc < 20 紧急」；15 ≤ soc < 20 仍命中全局规则。若业务希望全局优先，只需改 `MATCH_ORDER` 一处（并同步画板泳道顺序） |
| 顺序唯一事实源 | 比较器放在实体 `AlertRule.MATCH_ORDER`，阈值节点与列表接口共用：**列表 = 画板 = 实际命中顺序**（列表接口返回顺序随之变为「站点规则在前、全部站点在后」，返回结构不变） |
| **随附的缺陷修复：清空不生效** | `AlertRuleService.update` 原用 `updateById`，MyBatis-Plus 默认跳过 null → 「改为全部站点 / 全部设备 / 默认文案」静默不生效（画板拖到全部站点、抽屉清空站点都受影响）。现对这三个可空列显式 SET（同事务），非空列仍跳过 null；`TelemetryAlertFlowIT#updateClearsSiteDeviceAndTemplate` 覆盖 |
| **随附的缺陷修复：租户隔离** | 原 `ThresholdNode` 查询只按 `enabled + metric`，无 `tenant_id` 条件（项目未启用 MyBatis-Plus 租户拦截器），评估又跑在无 TenantContext 的异步冲刷线程 → 租户 B 的「全部站点」规则会命中租户 A 的设备，告警一律记到默认租户 1。现 `TelemetryEvent` 携带设备所属租户，链路上下文优先用它，匹配要求 `rule.tenant_id = 设备租户`（两列均 NOT NULL DEFAULT 1，不存在 NULL 漏判）。单租户部署行为不变 |
| 生效时延 | 阈值节点规则缓存 60 秒：排序/改绑对之后上报的遥测最迟 1 分钟生效（画板保存提示已写明） |
| 验证 | `ThresholdNodeTest`（5 例：站点优先、兜底、sort/id、阈值不满足继续落兜底、跨租户）+ `TelemetryAlertFlowIT#siteRuleTakesPrecedenceOverGlobalFallback`（真实链路：站点规则 sort=99 仍先于 sort=0 的全局规则命中） |
| 已知未处理（系统性存量） | 数据级多租户隔离未统一实施：全库仅 5 处查询按 `tenant_id` 过滤，`AlertRuleService.list/update/delete` 与站点、设备等列表同样未按租户过滤。需架构决策（全局租户拦截器 vs 逐处过滤），本次未动 |

**彻底回滚（停应用 → 执行 SQL → 启动旧版本；新代码在列删除后查询 `sort` 会直接报错）**：

```sql
BEGIN;
CREATE TABLE alert_rule_sort_bak_v22 AS SELECT id, sort FROM alert_rule;  -- 画板顺序，删列前留底
DROP INDEX IF EXISTS idx_alert_rule_sort;
ALTER TABLE alert_rule DROP COLUMN IF EXISTS sort;
DELETE FROM flyway_schema_history WHERE version = '22';
COMMIT;
```

代码回滚后匹配顺序回到「无 ORDER BY」的旧行为（不确定），这是回滚的已知代价。
