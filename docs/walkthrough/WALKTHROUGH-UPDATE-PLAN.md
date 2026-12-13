# 走查笔记逐站改动清单（WALKTHROUGH-UPDATE-PLAN）

> 对象为桌面走查文件 `energy-ems-walkthrough.html`（292,803 B / 1,886 行 / 26 个 `<h2>`，含第 0 站全景预览和第 1–25 站，共 29 张内联 SVG）
> 文档最后修改：2026-11-21；对照基准：`energy-ems-v2` 当前 HEAD `39864e1`（README 已到 V93、568 UT / 363 IT）
> 实施状态（2026-11-28）：桌面 HTML 已按本计划更新并入库到 [energy-ems-walkthrough.html](energy-ems-walkthrough.html)；当前基线 `48fc7fa / V94`。本文保留逐项决策依据。

---

## 一、总览

### 1.1 站点分布统计

文档实际有 **26 个 `<h2>` 站**（第 0 站为全景预览，团队口径的「25 站」指第 1–25 站）。按克制判定标准统计：

| 判定 | 站数 | 站号 | 说明 |
|---|---|---|---|
| **保留** | 9 | 7、9、10、11、12、13、14、16、17 | 核心叙事未被新特性触及；最多随全局数字微调，无需单独动 |
| **小改** | 14 | 0、1、2、3、6、15、18、19、20、21、22、23、24、25 | 仅补全局版本号/测试数字/交叉引用/新增条目，主体不动 |
| **重写** | 3 | **4、5、8** | 核心叙事被新特性反转或明显失全：第 8 站标题与事实相反；第 5 站只覆盖 2/5 编解码器；第 4 站明写"未实现"的能力已落地 |
| **新增** | 3（提案） | 4A、5A、8A | 物模型与 MQTT 流量优化、SunSpec/华为编解码、OCPP 充电桩接入 |
| 合计（现有站） | 26 | 0–25 | 9 保留 + 14 小改 + 3 重写 |

> 判定原则：**只因全局版本号/测试数字变化判「小改」；核心叙事被新特性反转或大段失效才判「重写」**。未把所有站都判成重写。

### 1.2 工作量预估

| 项 | 数量 | 备注 |
|---|---|---|
| 需改正文的现有站 | 17（14 小改 + 3 重写） | 小改多为 1–3 处文本替换；重写为整站结构重组 |
| 现有 SVG 总数 | 29 | 全部为手写内联 `<svg>`，单行、坐标手算 |
| 必须重画 SVG | 2 | 第 4 站「设备接入与遥测落库流程图」「HTTP遥测缓存与落库时序图」 |
| 必须微调 SVG | 1 | 第 0 站「系统全景分层图」（接入层补 OCPP/SunSpec/压缩短码，横扩层补 V91–V93） |
| 建议微调 SVG | 1 | 第 0 站「一帧遥测的时序图」（可选：补 OCPP 事务旁路，非必须） |
| 不动 SVG | 25 | 其余各站图示逻辑仍成立 |
| 新增 SVG | 3–4 | 三个新站各 1 张；OCPP 站建议再加 1 张计费桥接时序 |
| 总工时粗估 | **约 25–30 人时（≈4 人日）** | 重写 3 站约 10h；新增 3 站约 9h；小改与全局约 6h；校验约 3h |

### 1.3 推荐执行顺序

1. **先做全局文本基线**（低风险、高收益）：头部版本号、全站测试数字、Flyway 版本、Mapper XML 说明、git 基线。见第五节。此步先做可避免后面逐站重复改。
2. **重写第 8 站**（最高价值：标题与事实相反），再第 5 站，再第 4 站（第 4 站含 2 张 SVG 重画，放最后避免返工）。
3. **新增 3 站**：8A → 4A → 5A。用 `id="stop8a"` 等新锚点插入目标站之后，**不重排现站编号**。
4. **最后改第 0 站**：全景图 + 阅读地图要反映新增站号与最终测试数字，放最后一次性定稿。
5. **收尾校验**：`section.stop` 数量、`aria-label` 数量、`href="#stopN"` 锚点、SVG marker id 冲突、`<style>` 块完整、文件 UTF-8 与体积。见第六节。

---

## 二、逐站清单表

> 优先级：**P0** = 事实错误/误导，必须改；**P1** = 新增能力缺失，强烈建议；**P2** = 数字/引用刷新，可批量处理。
> SVG 列：🔴重画 / 🟡微调 / ⚪不动 / —该站无图。

| 站 | 标题 | 判定 | 具体改动点 | 代码证据路径 | 优先级 | SVG |
|---|---|---|---|---|---|---|
| **0** | 全景预览：三张图看懂全篇 | **小改** | ① 头部技术栈 `Spring Boot 3.3.5` → `4.1.3`（line 65，全站第一处）；② `meta`「全篇 25 站」→ 28 站；③ 全景图接入层补 OCPP WebSocket / 华为 SUN2000 / SunSpec A·B / MQTT 压缩短码；④ 横扩层 chip「V74/V75/V77」补 V91–V93；⑤ 阅读地图「七·前端与生产 22-25」补新站 | `README.md:5,96,98`；`backend/.../ocpp/`；`backend/.../protocol/{HuaweiSun2000Codec,SunSpecCodec,MqttJsonCodec}.java` | P0（版本）/ P1（图） | 🟡1 张 + ⚪2 张 |
| **1** | 请求链 | **小改** | ① 静态扫描「225 接口 / 读 97 写 128 / 规则 71 条」需重跑刷新；② 补一句边界：OCPP 握手走 WebSocket，`OcppHandshakeInterceptor` 以 `ak_` 子协议凭据认证，不经本站 4 个 MVC 拦截器，但共用 `DeviceApiKeyService`；③ `ModuleAccessRules` 新增 `/api/ocpp/** → evcs/admin` 规则需纳入规则表口径 | `backend/src/main/java/com/energy/ocpp/OcppHandshakeInterceptor.java`；`backend/src/main/java/com/energy/common/config/ModuleAccessRules.java:80` | P2 | ⚪2 张 |
| **2** | 登录到会话 | **小改** | ① 补设备凭据第二条验证路径：OCPP 握手 `ak_` → `DeviceApiKeyService.verify`（无用户会话、无 TenantContext，与遥测 Key 同一套哈希凭据）；② 测试数字随全量基线刷新 | `backend/.../ocpp/OcppHandshakeInterceptor.java`；`backend/.../iot/auth/DeviceApiKeyService.java` | P2 | ⚪2 张 |
| **3** | 权限与模块 | **小改** | ① 模块门补 `/api/ocpp/**`（evcs 或 admin）规则；② 菜单树补 V93 种子「充电桩(OCPP)」`/admin/ocpp` 路径与 `OcppChargers.vue`；③ 复核「9 个无显式角色 Controller」名单（OCPP Controller 走模块门 + 设备凭据） | `V93__ocpp_menu_seed.sql:14`；`frontend/src/views/admin/OcppChargers.vue`；`ModuleAccessRules.java:80` | P1 | ⚪2 张 |
| **4** | 设备接入到遥测落库 | **重写** | ①「5. MQTT 多了哪些环节」整节重构：补 PayloadCompressionUtil 的 gzip/deflate magic 识别 + 压缩炸弹防护、MqttJsonCodec 短码数组 `[[metricCode,value,ts?],...]`、max-packet-bytes 65536 / max-decompressed-bytes 262144、EMQX/K8s configmap 同步、`simulators/mqtt_compact/`；②「1./6. 边界」中原写"物模型版本绑定未实现"已落地：`thing_register_map`/`sunspec_point_map` 版本快照、模板继承、批量导入 API、ThingPointMapFacade 统一读门面、V90 版本化点位、前端 Products.vue；③「跟着代码读的入口」补新类路径；④ 时序图/流程图插入解压与短码解码环节 | `backend/.../iot/protocol/{PayloadCompressionUtil,MqttJsonCodec}.java`；`backend/.../device/thingmodel/ThingPointMapFacade.java`；`V90__thing_model_versioned_points.sql`；`simulators/mqtt_compact/` | **P0** | 🔴2 张 |
| **5** | 工业协议编解码：字节流怎样变成一帧遥测 | **重写** | ① 标题/meta 从 Modbus+IEC104 改为覆盖 5 类编解码器；②「字布局紧凑排列」不再普适——华为 SUN2000 按**绝对稀疏地址取字**，与旧紧凑 codec 并存，topic 第四段 `frameStart`；③ 新增 SunSpec A/B：A=网关解析 `[ID][L]` 模型链 + 动态 `sunssf`（`simulators/sunspec/`）；B=后端原生 `SunSpecCodec` + `SunSpecModelCatalog` + V89 映射表 + API；④ ProtocolRegistry 路由表更新；⑤ 测试数字刷新（ProtocolSpiIT / Iec104CodecTest 之外新增 SunSpec、华为用例） | `backend/.../protocol/{HuaweiSun2000Codec,SunSpecCodec,SunSpecModelCatalog}.java`；`V89__sunspec_point_map.sql`；`simulators/{huawei_sun2000,sunspec}/`；`docs/protocol/PROTOCOL-STANDARDS.md` | **P0** | — |
| **6** | 遥测到计费与收益 | **小改** | ①「5. 收益日结算」补 OCPP 计费防双计费收敛点：`ChargeSessionService.scan()` 排除 `protocol='ocpp'`、V92 `ocpp_transaction.charge_session_id` 行锁、`OcppBillingBridge.settleFromOcpp`、receipt 幂等；② 强调原功率曲线推断路径对 ocpp 桩不再触发，避免重复计费 | `backend/.../evcs/service/ChargeSessionService.java:70-71`；`backend/.../ocpp/OcppBillingBridge.java`；`V92__ocpp_billing_bridge.sql` | **P1** | ⚪2 张 |
| **7** | 需量分析：一页只读账单的趋势图 | **保留** | 纯读路径，无新特性触及；无需单独改动 | — | — | — |
| **8** | 充电会话：**桩不说话，账单从功率曲线里长出来** | **重写** | ① **标题与核心叙事反转**：OCPP 桩会主动上报事务（`TransactionEventHandler`），不再只能靠功率曲线推断；标题改为「功率曲线推断与 OCPP 主动报事务并存」之类；②「1. 会话是推断出来的」拆成两条路径：Modbus/MQTT/SunSpec 桩仍按 2 分钟窗口推断；`protocol='ocpp'` 桩由 OCPP 事务驱动，`scan()` 已排除；③ 补 V91 四表、V92 桥接列、12 入站 Handler（5 完整 + 7 合法应答待扩展）、9 远程命令、Get/SetVariables、128 OCA schema 前置校验、**有意不实现 ProtocolCodec**；④ 计费收敛点见第 6 站与新增 8A 站；⑤ 保留原 OFFLINE_MINUTES 待办与 EvcsPricingIT 实证 | `backend/.../ocpp/handler/TransactionEventHandler.java`；`backend/.../ocpp/OcppBillingBridge.java`；`V91__ocpp_csms.sql`；`V92__ocpp_billing_bridge.sql`；`backend/src/main/resources/ocpp/schemas/2.0.1/`（128 个）；`backend/.../evcs/service/ChargeSessionService.java:70-71` | **P0** | — |
| **9** | 能碳核算：一度外购电的碳排放怎样算出来 | **保留** | 无新特性触及 | — | — | — |
| **10** | 页面上的一个数字，怎样由公式算出来 | **保留** | 公式引擎未被本批演进触及；配套文档仍有效 | — | — | ⚪2 张 |
| **11** | 告警评估 | **保留** | 责任链/去重/恢复逻辑未被本批演进触及；V74 口径仍成立 | — | — | ⚪2 张 |
| **12** | 一张工单背后的工程机制 | **保留** | V77 outbox 口径仍成立；未被本批演进触及 | — | — | ⚪2 张 |
| **13** | AI 与策略 | **保留** | V88 策略指纹唯一性已体现在原文；无实质变化 | — | — | ⚪2 张 |
| **14** | VPP 履约与结算 | **保留** | 无新特性触及 | — | — | ⚪2 张 |
| **15** | 能耗分析与指令下发：读的拼图与写的回路 | **小改** | ①「3. 指令下发链」补 OCPP 9 条远程命令（含 Get/SetVariables）为第二条写回路，与 Modbus 编码链并列；② `thing_register_map` 缓存 evict 口径随批量导入 API 更新；③ 测试数字刷新 | `backend/.../ocpp/`（远程命令）；`backend/.../device/thingmodel/ThingPointMapFacade.java` | P2 | — |
| **16** | 自定义报表：行是指标，列是自然日 | **保留** | 无新特性触及 | — | — | — |
| **17** | 可视化编辑器：一次图、看板设计器与大屏存的是什么 | **保留** | 无新特性触及 | — | — | — |
| **18** | 系统怎样"站起来"，依赖缺席时什么还在工作 | **小改** | ① Flyway 目标版本 V77/V80/V82 → V93（迁移段描述同步：V86–V87 计量摄入完整性、V88 策略指纹、V89 SunSpec、V90 物模型版本化、V91–V93 OCPP）；② 条件 Bean 补 OCPP / 压缩短码相关；③ 持久化层补 `mapper-locations: classpath*:/mapper/**/*.xml` 显式配置（19 XML / 49 语句、注解归零）；④ 测试数字刷新 | `README.md:96,171`；`backend/src/main/resources/application.yml:51`；`docs/architecture/MAPPER-XML-MIGRATION-DESIGN.md` | P1 | ⚪2 张 |
| **19** | 一条日志的一生：从请求进来到出不去的是什么 | **小改** | ① 实证数字 `~430 UT + 231 IT` → `568 UT + 363 IT`；② 补 OCPP 日志脱敏：`OcppLogSanitizer` 对 `ak_` 密钥只留后 4 位、握手子协议密钥不回显；③ PLAYBOOK 条数复核（原记 23 条） | `backend/.../ocpp/OcppLogSanitizer.java`；`backend/.../ocpp/config/OcppWebSocketConfig.java:19`；`README.md:240-241` | P0（数字） | — |
| **20** | 一座工商储站，从客户开通到月度交付 | **小改** | ① 业务交接补 OCPP 桩接入环节（握手凭据、事务上报、计费桥接）；② 菜单/页面路径 `/admin/ocpp`；③ 测试数字刷新；④ 保留 V81 投运签认与收款台账口径 | `V93__ocpp_menu_seed.sql`；`backend/.../ocpp/OcppBillingBridge.java` | P2 | ⚪2 张 |
| **21** | 把走查变成自己的分析方法 | **小改** | ① 实证数字 `ComputedPointWalkthroughIT 10 例 / 定向回归 37 例` 随全量基线刷新；② 结业自测第 2 题「第 3、5、11 站」→ 指向重写后的第 5 站与新增 5A；第 3 题「第 6、10 站」→ 补第 8A；③ 三层定位法补 OCPP 入口层（WebSocket 握手不在 /api 拦截器链） | `README.md:240-241` | P2 | ⚪2 张 |
| **22** | 前端基座：从 axios 拦截器到动态菜单 | **小改** | ① 测试基线 `7 spec / Playwright 6 spec` → 前端 65 tests + 48 E2E；② 动态菜单路由补 `/admin/ocpp`；③ 可提及 `frontend/src/api/ocpp.ts` 为新 API 层入口 | `frontend/src/api/ocpp.ts`；`frontend/src/views/admin/OcppChargers.vue`；`docs/reviews/PROJECT-COMPLETENESS-AUDIT.md` | P1（数字） | — |
| **23** | 平台与资产域页面：**admin/ 15 页** + 向导 + 设备详情 | **小改** | ① 标题/meta `15 页` → `16 页`（新增 `OcppChargers.vue`）；② 权限矩阵表补 OCPP 页一行（路由 `/admin/ocpp`、菜单「充电桩(OCPP)」）；③「3. Products.vue 物模型」补版本快照、模板继承、批量导入 API、V90 版本化点位；④ 原「版本绑定前后端都未实现」怪癖仍需保留（V90 是点位版本化，非设备绑定） | `frontend/src/views/admin/OcppChargers.vue`；`V93__ocpp_menu_seed.sql:14`；`V90__thing_model_versioned_points.sql`；`docs/reviews/PROJECT-STRUCTURE-AUDIT.md` | **P0**（页数）/ P1（物模型） | — |
| **24** | 运营域页面：从大屏兜底到收益错标 | **小改** | ① 实证数字 `7 vitest spec + Playwright 6 spec` → 65 tests / 48 E2E；②「5. 前端怪癖与未完成清单」补 OCPP 页已上线；③ 保留 30 共享组件与 18 目录口径（OCPP 页在 admin，不属本目录范围） | `docs/reviews/PROJECT-COMPLETENESS-AUDIT.md` | P1 | — |
| **25** | 横向扩展：双实例下谁在说话 | **小改** | ① 代码基线 `3e998f3` → `39864e1`；② 测试数字 `472/257`、`478/258` → `568/363`；③ 补 OCPP 部署边界：WebSocket 握手无共享订阅语义、OCPP 事务幂等靠 `charge_session_id` 唯一索引 + 行锁；④ Mapper XML 迁移后 claimBatch 的 `<select affectData="true">` dirtySelect 语义对租约认领的影响 | `docs/architecture/MAPPER-XML-MIGRATION-DESIGN.md`；`V92__ocpp_billing_bridge.sql:12`；`README.md:240-241` | P1 | — |

---

## 三、新增站提案

> 全部建议用**新锚点、不重排现站号**，避免改动 20+ 处 `href="#stopN"` 与第 0 站 chip。插入位置指「紧跟在某站 `</section>` 之后」。

### 3.1 新增 8A 站 · OCPP 2.0.1 充电桩接入与计费桥接 【最推荐】

- **插入位置**：第 8 站 `</section>` 之后（line 805 后），锚点 `id="stop8a"`，`data-title="第 8A 站 · OCPP 充电桩接入"`。
- **理由**：第 8 站标题已被 OCPP 事实反转，必须有一个专门站点承载新叙事，否则第 8 站重写后会过长且失焦。这是本批演进最大的增量（40 个 Java 类、V91+V92+V93、128 个 OCA schema、前端页与模拟器）。
- **建议目录**：① 握手：Sec-WebSocket-Protocol 带 `ak_`（不写 query、不回显）；② 12 入站 Handler（5 完整 + 7 合法应答待扩展）；③ 9 远程命令 + Get/SetVariables；④ 128 schema 前置校验；⑤ 计费防双计费收敛点（`scan()` 排除 ocpp、`settleFromOcpp`、receipt 幂等、`charge_session_id` 行锁）；⑥ 有意不实现 ProtocolCodec（与第 5 站编解码器体系的关系）；⑦ 前端页与 `simulators/ocpp_charger/`。
- **衔接**：承接第 8 站（功率曲线推断）→ 对比第 6 站（收益结算）→ 回指第 3 站（模块门 `/api/ocpp/**`）与第 23 站（菜单页）。
- **代码证据**：`backend/src/main/java/com/energy/ocpp/`（40 类）、`V91__ocpp_csms.sql`、`V92__ocpp_billing_bridge.sql`、`V93__ocpp_menu_seed.sql`、`docs/protocol/OCPP-INCREMENTAL-DESIGN.md`、`simulators/ocpp_charger/`。
- **SVG**：新增 1 张「OCPP 桩从握手到事务结算」流程图；建议再加 1 张「OCPP 与功率曲线推断的计费收敛」时序图。

### 3.2 新增 4A 站 · 物模型版本化与 MQTT 流量优化

- **插入位置**：第 4 站 `</section>` 之后（line 581 后），锚点 `id="stop4a"`。
- **理由**：物模型版本快照/模板继承/批量导入/统一读门面，与 MQTT 压缩短码/炸弹防护/上限配置是两条独立增量，塞进第 4 站会让该站膨胀；独立成站便于逐条勾选。
- **建议目录**：① `thing_register_map` / `sunspec_point_map` 版本快照与模板继承；② 批量导入 API；③ `ThingPointMapFacade` 统一读门面与 5min 缓存 evict；④ V90 版本化点位；⑤ MQTT 压缩：`PayloadCompressionUtil` magic 识别 + 炸弹防护、`MqttJsonCodec` 短码数组、65536/262144 上限、EMQX/K8s configmap、`simulators/mqtt_compact/`；⑥ 与第 4 站通用帧校验的边界。
- **衔接**：承接第 4 站（HTTP 摄入）→ 分流到第 5A 站（协议解码）→ 回指第 23 站（Products.vue）。
- **代码证据**：`backend/.../device/thingmodel/ThingPointMapFacade.java`、`V90__thing_model_versioned_points.sql`、`backend/.../iot/protocol/{PayloadCompressionUtil,MqttJsonCodec}.java`、`simulators/mqtt_compact/`。
- **SVG**：新增 1 张「物模型点位 → MQTT 压缩短码 → 落库」数据流图。

### 3.3 新增 5A 站 · SunSpec 与华为 SUN2000 编解码

- **插入位置**：第 5 站 `</section>` 之后（line 613 后），锚点 `id="stop5a"`。
- **理由**：第 5 站重写后仍需覆盖 Modbus/IEC104 基础，SunSpec A/B 与华为绝对稀疏地址是另一套世界观（模型链 + 动态 sunssf vs 紧凑字布局），独立成站更清晰。
- **建议目录**：① 华为 SUN2000：绝对稀疏地址按字取、与旧紧凑 codec 并存、topic 第四段 `frameStart`、`simulators/huawei_sun2000/`；② SunSpec A：网关解析 `[ID][L]` 模型链 + 动态 `sunssf`、`simulators/sunspec/`；③ SunSpec B：后端原生 `SunSpecCodec` + `SunSpecModelCatalog` + V89 映射表 + API；④ 与 `ProtocolRegistry` 的关系（OCPP 有意不注册 Codec 的对照）。
- **衔接**：承接第 5 站 → 与新增 4A 站的物模型点位呼应 → 对照新增 8A 站「不实现 ProtocolCodec」。
- **代码证据**：`backend/.../protocol/{HuaweiSun2000Codec,SunSpecCodec,SunSpecModelCatalog}.java`、`V89__sunspec_point_map.sql`、`simulators/{huawei_sun2000,sunspec}/`、`docs/protocol/PROTOCOL-STANDARDS.md`。
- **SVG**：新增 1 张「三种解码路径（紧凑 Modbus / 稀疏华为 / 模型链 SunSpec）」对比图。

### 3.4 备选（不建议单独成站）

- **Mapper XML 迁移**（19 XML / 49 语句、注解归零、`mapper-locations` 显式配置、claimBatch 的 dirtySelect 语义）：跨站工程化改动，作为全局项写入第 18/25 站即可，不值得单列一站。
- **审计与工程化**（结构 7/10、完整性 7.5/10、4 批 git 提交、备份到 `D:\orca-backups\`）：作为「全局性改动」的注释行，不必成站。

---

## 四、SVG 图改动清单（按 `aria-label` 精确定位）

| # | aria-label（原图名） | 所在站 | 处置 | 理由 |
|---|---|---|---|---|
| 1 | 系统全景分层图 | 0 | 🟡**微调** | 「接入·设备与协议」节点需补 OCPP/华为/SunSpec/压缩短码；横扩层 chip 补 V91–V93。文字节点替换即可，坐标不变。 |
| 2 | 一帧遥测的时序图 | 0 | ⚪建议微调（可选） | 可在「派生计算」后补 OCPP 事务旁路一句；不改也能自洽，**最小改动优先不动**。 |
| 3 | 一条告警从产生到月度交付的泳道图 | 0 | ⚪不动 | 告警闭环叙事未变。 |
| 4 | 请求链流程图 | 1 | ⚪不动 | HTTP 拦截器链未变；OCPP 走 WebSocket，不在此图范围。 |
| 5 | 请求链时序图 | 1 | ⚪不动 | 同上。 |
| 6 | 登录流程图 | 2 | ⚪不动 | 用户登录链未变。 |
| 7 | 登录时序图 | 2 | ⚪不动 | 同上。 |
| 8 | 权限与模块流程图 | 3 | ⚪不动 | 模型仍成立；菜单新增在正文表述即可。 |
| 9 | 权限与菜单时序图 | 3 | ⚪不动 | 同上。 |
| 10 | **设备接入与遥测落库流程图** | 4 | 🔴**重画** | 需在「协议解码」与「校验入队」之间插入解压 + 短码还原节点；管理端补物模型版本/批量导入入口。 |
| 11 | **HTTP遥测缓存与落库时序图** | 4 | 🔴**重画** | 需在入队前补解压/短码解码步骤；`ThingPointMapFacade` 读取门面可并入校验节点说明。 |
| 12 | 计费与收益流程图 | 6 | ⚪不动 | 账单主链未变；OCPP 桥接在正文补。 |
| 13 | 日账单生成时序图 | 6 | ⚪不动 | 同上。 |
| 14 | 从原始遥测到小时聚合、站点汇总、并集时间键、AST求值的数据流 | 10 | ⚪不动 | 公式引擎未变。 |
| 15 | 管理员改公式后查看者取数用新公式重算历史窗口 | 10 | ⚪不动 | 同上。 |
| 16 | 告警评估流程图 | 11 | ⚪不动 | 未变。 |
| 17 | 告警评估时序图 | 11 | ⚪不动 | 未变。 |
| 18 | 工单请求、主单与操作留痕和 outbox 同事务、提交后通知流程 | 12 | ⚪不动 | 未变。 |
| 19 | 两个HTTP请求读到open后竞争条件更新，一次成功一次409 | 12 | ⚪不动 | 未变。 |
| 20 | 预测与调度建议流程图 | 13 | ⚪不动 | 未变。 |
| 21 | 策略下发与后台作业流程图 | 13 | ⚪不动 | 未变。 |
| 22 | VPP 签约调度结算流程图 | 14 | ⚪不动 | 未变。 |
| 23 | VPP 月结更正时序图 | 14 | ⚪不动 | 未变。 |
| 24 | Spring Boot 启动：主类、Flyway、条件Bean、覆盖校验、Runner、定时任务 | 18 | ⚪不动 | 图中未写具体 Flyway 版本号，「Flyway 迁移」泛称仍成立。 |
| 25 | Flyway连接库、迁移成功后Runner检查扩展并注册定时任务 | 18 | ⚪不动 | 同上。 |
| 26 | 单站客户开通到月度交付业务泳道图 | 20 | ⚪不动 | 业务角色与交接未变；OCPP 在正文补。 |
| 27 | 同客户同站 HTTP 业务时序图 | 20 | ⚪不动 | 同上。 |
| 28 | 从症状出发依次检查入口层、数据层、伴生层，再设计验证实验并记录边界 | 21 | ⚪不动 | 方法论图，未变。 |
| 29 | 删除一个小时的源数据，小时与日结果缺数，补数刷新后恢复 | 21 | ⚪不动 | 未变。 |
| **新增 A** | （新）OCPP 桩从握手到事务结算流程图 | 8A | ✨新增 | 见第三节 3.1。 |
| **新增 B** | （新）OCPP 与功率曲线推断的计费收敛时序图 | 8A | ✨新增（建议） | 防双计费收敛点可视化。 |
| **新增 C** | （新）物模型点位 → MQTT 压缩短码 → 落库 数据流图 | 4A | ✨新增 | 见第三节 3.2。 |
| **新增 D** | （新）三种解码路径对比图 | 5A | ✨新增 | 见第三节 3.3。 |

**汇总**：现有 29 张 → 重画 2、微调 1、建议微调 1、不动 25；新增 3–4 张，最终约 32–33 张。

---

## 五、全局性改动（跨站统一修改项）

> 这些项应一次性批量处理，避免逐站遗漏。下列为在文档中**实际定位到**的行号；主理人提示的「486/318」在本文档中未检索到，实际过期数字为下列四组，以实际命中为准。

| 项 | 文档现状（行号） | 目标值 | 影响站点 |
|---|---|---|---|
| Spring Boot 版本 | `Spring Boot 3.3.5`（line 65） | `Spring Boot 4.1.3` | 头部（全篇第一眼） |
| 测试基线 A | `~430 UT + 231 IT`（line 1527） | `568 UT / 363 IT` | 19 |
| 测试基线 B | `472 项单测 / 257 项集成`（line 1854） | `568 UT / 363 IT`（并保留"已推送批次"历史语境或改成当前批次说明） | 25 |
| 测试基线 C | `478 项单测 / 258 项集成`（line 1855） | `568 UT / 363 IT`（同上） | 25 |
| 前端测试基线 | `7 spec + Playwright 6 spec`（line 1696）/ `7 个 vitest spec + Playwright 6 spec`（line 1796） | `65 tests + 48 E2E`（保留 7 spec 为历史口径时可并列） | 22、24 |
| 代码基线 hash | `3e998f3`（line 1802） | `39864e1`（HEAD） | 25 |
| Flyway 目标版本 | `V73`（line 172 历史语境保留）；`V74/V75/V77`（line 1802）；`V80→V82`（line 1438 历史演练保留） | 现网目标 `V93`；新增迁移段说明 V86–V93；历史演练段保留但注明「历史版本」 | 18、25（1 保留原样） |
| Mapper XML 迁移 | 文档无相关说明 | 补一句：`mapper-locations: classpath*:/mapper/**/*.xml`，19 XML / 49 语句、注解归零；`claimBatch` 的 `<select affectData="true">` dirtySelect 语义 | 18、25 |
| OCPP 关键词 | `OCPP` 命中 **0** 处 | 在 3、4A、5A、8、8A、6、22、23 补入 | 见各站 |
| SunSpec / 压缩短码 / `charge_session_id` | 命中 **0** 处 | 在 4、4A、5A、8A、6 补入 | 见各站 |
| 物模型 / Modbus / MQTT 关键词 | 已有 12 / 8 / 22 处 | 仅扩充，不重写 | 4、5、15、23 |
| git 现状 | 文档散见旧 hash（line 172/1802 等） | 统一以 `39864e1` 为当前基线；4 批提交（b5d65a0 / 03fcd09 / abb7d2d / 39864e1）可在头部注记 | 头部、25 |
| 审计结论 | 文档未引用 | 可在头部 or 第 21 站补：结构 7/10、完整性 7.5/10；备份在 `D:\orca-backups\energy-ems-v2\` | 头部、21 |

---

## 六、风险与注意事项

1. **单行 SVG 的结构化修改风险最高**。多数 `<svg>` 是单行、坐标手算（例：line 127 请求链流程图约 5KB、line 250 登录流程图单行）。插入节点需要同步调整：后续节点 `y` 坐标、连线 `x1/y1/x2/y2`、菱形 `points`、`viewBox` 高度、底部说明 `y`。**建议**：能只改 `<text>` 文案的（第 0 站全景图）绝不移动坐标；必须重画的（第 4 站 2 张）整段替换 `<svg>...</svg>`，不要逐属性拼改。
2. **SVG marker id 全文档复用/冲突**。如 `id="ah"`、`id="ahr"` 在第 1、2 站都出现，`id="panA/B/C"` 在第 0 站。同一 HTML 文档中 id 应唯一；新增图的 marker 必须用新前缀（如 `ocppA`、`compactA`），否则 `marker-end="url(#...)"` 可能指向别处的定义。改完用 `grep -o 'id="[^"]*"'` 查重。
3. **`<style>` 块位置敏感**。line 124 的 `.dg ...` 样式块嵌在第 1 站内，但对全文所有 `.dg` SVG 生效；移动或删除第 1 站时务必保留。新增图沿用 `class="dg"` + `var(--text)/var(--muted)` 才能跟随暗色模式。
4. **`<!--dg2-begin-->` / `<!--dg2-end-->` 标记**（line 247 / 254）疑似外部生成工具的边界，编辑第 2 站时保留标记。
5. **目录由运行时脚本生成**（line 1863–1884）：`section.stop` + `data-title` → `#toc`。新增站只要加 `<section class="stop" id="stop8a" data-title="…">` 就会自动进目录，**无需手改 nav**；但 `IntersectionObserver` 依赖 id 唯一。
6. **站内交叉引用是硬编码锚点**：`href="#stop25"`（line 611、785、934、1023、1057）、`href="#stop12"`（line 1830）、`href="#stop20"`（line 687）等。**强烈不建议重排站号**；新增站用 `stop4a/5a/8a` 规避。改完 `grep -o 'href="#stop[0-9a-z]*"'` 与 `grep 'id="stop'` 对照检查失效锚点。
7. **不要整文件重写/格式化**。292KB / 1886 行，HTML 混排 SVG 与块注释；用 Write 覆盖极易破坏编码或丢失注释。用精确 `Edit` 逐段替换，改前备份（建议复制到 `D:\orca-backups\` 下的临时副本，注意与既有备份区分）。
8. **口径诚实性**：本次新增能力中，OCPP 的 7 个 Handler 仍是「合法应答待扩展」、前端 OCPP 页刚上线、真实 MQTT 共享订阅与双实例全链部署**未验收**；改写时不要写成"已完成闭环"。第 8 站原有的「OFFLINE_MINUTES 无调用点」待办、第 5 站华为/SunSpec 的口径差异，都要如实保留。
9. **V90 版本化点位 ≠ 设备绑定版本**。第 23 站原怪癖「物模型版本与设备实例的绑定前后端都未实现」依然成立，补 V90 时不要误改成"已实现绑定"。
10. **第 6/8 站防双计费收敛点是跨站同一事实**，只在两处（6 站收益、8A 站新站）详述，第 8 站重写时只做指针，避免三处不一致。

---

## 七、勾选决策建议（给用户）

| 决策项 | 建议 |
|---|---|
| 是否重写第 8 站（标题反转） | ✅ 必须，P0 |
| 是否新增 8A OCPP 站 | ✅ 强烈建议（否则第 8 站会失焦） |
| 是否重写第 5 站（补华为/SunSpec） | ✅ 建议；若时间紧，可先只改 meta + 追加一节，暂列「小改」 |
| 是否重写第 4 站（含 2 张 SVG 重画） | ✅ 建议；SVG 是最耗时项，可拆成两批：先文字后图 |
| 是否新增 4A / 5A 站 | ⭕ 可选；若选"只改现有站"，就把内容并入第 4/5 站，SVG 新增改为在现有图中加节点 |
| 全局数字与版本刷新 | ✅ 必须，P0，一次批量完成 |
| 第 0 站全景图微调 | ✅ 建议，放在最后做 |

> 以上清单可直接逐条勾选；勾选后由主理人决定派工与批次。
