# 项目内容结构审查报告（energy-ems-v2）

> **历史快照补记（2026-11-26 · 基线 39864e1）**
> 本报告是 `e03ea20` / `b5d65a0` **之前**的工作区快照，正文以现在时写的结论**只对快照时点成立**，不得据此判断当前仓库状态。此后 4 批提交 `b5d65a0 / 03fcd09 / abb7d2d / 39864e1` 已把相关 P0/P1 **全部闭环**：
> - P0「核心交付模块未纳入版本控制」（OCPP 40 类 / 128 schema / V86–V92 / 模拟器 / 脚本）、P0「130MB 快照 + 残留污染」→ 已入库、残留移出至 `D:\orca-backups\energy-ems-v2\` 并清理；
> - P1「主干文档滞后 / README 写 V89 / 486·318」→ 已订正到 **V93 / 568 UT·92 套件 + 363 IT·88 套件（verify 实跑）**；README 体积 20KB→**21KB**、`ARCHITECTURE-OVERVIEW.md` 11.5KB→**13.8KB**、版本 2026-11-05→2026-11-26 并补 3.6 / 3.7；
> - 「Mapper XML 0 个」→ 19 份 XML / 49 条语句已落地、Mapper 接口 SQL 注解归零（`03fcd09`）；
> - 菜单不可达（`/admin/ocpp` 缺 sys_menu 行）→ `V93` 已补 C 节点并绑 SUPER_ADMIN。
> **数字口径**：`620 / 101` 是把 `surefire-reports` 下 9 个历史残留 `*IT.txt`（合计 52 例）重复计入的错误口径，**不得再当权威数字**；权威为 568 UT / 92 套件 + 363 IT / 88 套件，UT 较历史**零增长**（不是「净增约 52 例」）。
> **分数**：本报告 `7/10` 仅适用于快照时点。
> **P2 未闭环项保留**：正文第五节 P2（模拟器/脚本结构、配置层级、前端 api 平铺、文档命名）及另一份完整性报告 P2（OCPP KI 关闭证据、7 Handler 深度业务、出站 schema 校验、设备实例绑定版本、多实例会话亲和等）仍按账本受控延期，**不要一并勾掉**。

> 审查人：高见远（Gao）· 架构师　|　审查日期：2026-11-25
> 审查性质：**只读分析**，未修改任何业务源码；本报告为唯一新增文件。
> 方法：目录树遍历（find/ls）、文件计数、逐文件读取、跨文件 import 扫描、git 状态核对。所有结论均附路径证据。

---

## 一、结构现状总览

### 1.1 顶层目录树摘要

```
energy-ems-v2/
├── backend/          Maven 根模块（无聚合 pom，正确）
│   ├── src/main/java/com/energy/   467 个主类，按业务域分包
│   ├── src/main/resources/         application*.yml + db/migration + ocpp/schemas + sunspec/models
│   ├── src/test/java/com/energy/   183 个测试类（含 arch/ 守卫）
│   ├── docs/                       1 篇独立文档（revenue-reconciliation.md）
│   ├── logs/                       运行日志（已 gitignore）
│   └── archunit_store/             空目录
├── frontend/         Vue3 + Vite（src 144 文件：77 vue / 65 ts，e2e 10）
├── mobile/           uni-app（含 dist/ 构建产物，已 gitignore）
├── simulators/       huawei_sun2000 / sunspec / mqtt_compact / ocpp_charger（17 文件）
├── docs/             29 文件（协议/架构/运维/ADR/计划混排）
├── deploy/           compose 配套：nginx / emqx / monitoring / sql / 备份脚本
├── k8s/              16 份清单 + README
├── scripts/          3 个 Python 门禁脚本
├── 13-logdiag-2/     ⚠ 未跟踪的整份项目快照，939 文件 / 130MB，自带 .git
├── 根目录文档        README.md / TECH-DEBT.md / TECH-DEBT-ARCHIVE.md / QUALITY-GATES.md / docker-compose.yml / .env*
```

### 1.2 文件数量统计表

> 统计口径：排除 `target/`、`node_modules/`、`.git/`；构建产物单独标注。

| 路径 | 文件数 | 关键构成 |
|---|---:|---|
| `13-logdiag-2/` | 939 | 完整项目副本（含 backend/frontend/mobile/docs/k8s/deploy、自带 .git、target jar、dist zip） |
| `backend/` | 895 | 主类 467、测试 183、迁移 SQL 90、OCPP schema 128、SunSpec model 4、Mapper XML **0** |
| `frontend/` | 647 | src 144、e2e 10、其余为依赖/配置/产物 |
| `mobile/` | 118 | 主体在 `dist/`，已 gitignore |
| `docs/` | 29 | 26 md + 1 html + adr/5 + capacity/1 |
| `simulators/` | 17 | 4 个子目录 + 3 个 `__pycache__/*.pyc` |
| `k8s/` | 16 | 15 yaml + README |
| `deploy/` | 16 | 监控 5、备份 4、EMQX 2、SQL 2、nginx 1 |
| `logs/` | 8 | 运行日志，已 gitignore |
| `scripts/` | 6 | 3 个 py + 3 个 pyc |
| 根目录 | 7 | README / TECH-DEBT×2 / QUALITY-GATES / docker-compose / .env / .env.example |

### 1.3 版本控制状态（影响结构完整性）

`git status --short` 显示以下**核心交付物当前为未跟踪（`??`）**：

- `backend/src/main/java/com/energy/ocpp/`（40 个 Java 文件，CSMS 全部实现）
- `backend/src/main/resources/ocpp/`（128 个 schema）、`backend/src/main/resources/sunspec/`
- `backend/src/main/resources/db/migration/V86__…V92__…`（7 个迁移）
- 新增协议类：`HuaweiSun2000Codec` / `SunSpecCodec` / `PayloadCompressionUtil` / `SunSpecModelCatalog` / `thingmodel/SunSpec*`（9 个）
- `simulators/`（17 文件）、`scripts/`（6 文件）、`13-logdiag-2/`（939 文件）、`QUALITY-GATES.md`、`TECH-DEBT-ARCHIVE.md`

> 说明：这可能是审查会话中的中间工作区状态，而非最终提交态；但从"交付结构"角度，克隆仓库后上述能力将不存在，必须在收尾时确认纳入版本控制。本次审查未执行任何 git 写操作。

---

## 二、分层与模块边界评估

### 2.1 优点（均有证据）

1. **分层方向总体正确，controller 不直连 DB（OCPP 除外）**
   - 对全部 `**/controller/*.java` 扫描 `import com.energy.*.mapper.*`：**零命中**。
   - 对 `**/service/**/*.java` 扫描 `jakarta.servlet` / `org.springframework.web` / `*.controller`：**零命中**，不存在 service 反向依赖 web 层。
   - **Mapper XML 0 个**，持久层统一走 MyBatis-Plus 注解/Wrapper，无 XML 与注解混用问题（统计：`find resources -name '*Mapper.xml'` = 0）。

2. **协议 SPI 与注册中心设计扎实**
   - `backend/src/main/java/com/energy/iot/protocol/ProtocolCodec.java:17-62` 定义 validate/decode/encode 双向契约；`ProtocolRegistry.java:29-41` 重复 protocolCode 启动即失败；5 个实现（MqttJsonCodec / ModbusRtuCodec / HuaweiSun2000Codec / SunSpecCodec / Iec104Codec）零配置接入。
   - 全局 fail-closed 风格一致：`HuaweiSun2000Codec.java:29-33`、`SunSpecCodec.java:25-28` 均明确"帧起始地址缺失即拒绝，绝不猜测"。
   - OCPP 侧 `OcppDispatcher.java:26-33` 用同样的"重复 action 启动失败"风格；`OcppDispatcher.java:13` 注释明确说明与 ProtocolRegistry 同风格。

3. **模块无环已有自动化守卫，且冻结账本为空**
   - `backend/src/test/java/com/energy/arch/ModuleDependencyArchTest.java:23-26` 以 `FreezingArchRule` + `SlicesRuleDefinition` 冻结模块环。
   - 冻结违规文件 `backend/src/test/resources/archunit-store/archunit-violations/55090cd2-…` 为 **0 字节** → 当前无冻结违规，说明历史 device→billing→revenue→dashboard→device 环已收敛消除（与 `TECH-DEBT.md` 记录的断环过程一致）。
   - 另有 `MeteringInvariantGuardTest.java`、`WriteEndpointGuardTest.java` 两道源码级守卫，架构约束不靠注释维系。

4. **跨协议数据落地统一收敛**
   - OCPP 未另起遥测通道：`ocpp/OcppMeteringMapper.java:3-6` 与 `ocpp/handler/MeterValuesHandler.java:5` 均复用 `device.service.TelemetryService` / `TelemetryReportRequest`；计费侧 `OcppBillingBridge.java:3-4` 复用 `BillingPeriodService` + `ChargeSessionService` 计价口径。
   - OCPP 不实现 ProtocolCodec 有明确书面理由：`docs/protocol/OCPP-INCREMENTAL-DESIGN.md:25` ——"长连接 WebSocket 与'编解码短帧'模型不同，直接在 ocpp 包内闭环"。因此四链路的形态差异是**有意设计**，不是各自为政。

5. **前端后台页面风格高度一致，无孤立组件**
   - `views/admin/` 16 页中 PageContainer 15 页、ProTable 13 页、FormDrawer 12 页；新增 `OcppChargers.vue` 完全沿用既有模式（PageContainer + ProTable + StatusTag）。
   - 对 77 个 `.vue` 逐一做反向引用扫描：**未发现孤立组件**。

6. **迁移命名规范，缺号有据**
   - 90 个文件统一 `V{n}__snake_case.sql`；缺号仅 V61、V76。`docs/operations/HORIZONTAL-SCALE-PLAN.md:11` 说明 V76 因"合法同刻样本会被合并"而延后，`README.md:170` 明确标注 V76 为空号 —— 属于有意预留，不是遗漏。

### 2.2 问题（详见第五节问题清单）

- 顶层存在 130MB 完整项目快照 `13-logdiag-2/`（P0）。
- 核心模块 OCPP、模拟器、脚本、V86–V92 迁移未纳入版本控制（P0）。
- 文档主干滞后于代码：README 写 V89、架构总览零提新协议、protocol-spi 停留 M2.1（P1）。
- `TECH-DEBT.md` 与 `TECH-DEBT-ARCHIVE.md` 拆分未去重（P1）。
- SunSpec/华为点位映射双份维护（P1）。
- OCPP 控制器直注 Mapper、根包 18 类平铺（P1）。
- 空目录、pyc、前端 api 平铺、配置层级不对称（P2）。

---

## 三、协议接入架构一致性评估

### 3.1 四条链路对比表

| 维度 | Modbus（通用 / 华为） | SunSpec（方案 B，后端解析） | MQTT 压缩短码 | OCPP 2.0.1 |
|---|---|---|---|---|
| **入口** | `iot/mqtt/TelemetryInboundHandler.java:88-96` 订阅 `energy/{sn}/telemetry/{start}` | 同 MQTT 入口（B）；A 方案由网关侧 `simulators/sunspec/gateway.py` 直接 HTTP 上报 | 同 MQTT 入口，topic 第五段 `gz`/`def` 或 magic byte 识别 | `ocpp/OcppWebSocketEndpoint.java:26,63-70` WebSocket `/ocpp/{cpId}` |
| **协议层** | `iot/protocol/ModbusRtuCodec` + `HuaweiSun2000Codec`（后者按绝对地址稀疏块，见类注释 20-27） | `iot/protocol/SunSpecCodec` + `SunSpecModelCatalog`，模型链自发现 + 运行时 SF 换算 | `iot/protocol/MqttJsonCodec`（紧凑分支）+ `PayloadCompressionUtil` | **不实现 ProtocolCodec**；包内 OcppMessage/OcppSchemaValidator 自理（理由见设计文档 §0） |
| **校验策略** | CRC 前置 + frameStart 缺失即拒绝 | 模型长度/SF 越界/点位缺失一律拒绝 | 解压上限 + fail-closed，压缩字节不进 codec 猜测（Handler:92-94） | OCA 官方 128 schema + 帧长上限 + `OcppReceiptService` 幂等 |
| **分发机制** | `ProtocolRegistry`（按 protocolCode，5 codec） | 同左 | 同左 | `OcppDispatcher`（按 action，12 handler；"与 ProtocolRegistry 同风格"） |
| **数据落地** | `TelemetryService.report` | `TelemetryService.report` + `device/thingmodel/SunSpecPointMap` 映射 | `TelemetryService.report` | `OcppMeteringMapper` → `TelemetryService.report`；`OcppBillingBridge` → 计费/会话 |
| **配置块** | `energy.telemetry`（application.yml:107） | `energy.telemetry` + `energy.billing.demand` | **顶层 `mqtt:`**（application.yml:203-218） | `energy.ocpp`（application.yml:83-99） |
| **模拟器** | `simulators/huawei_sun2000/`（3 py，真实寄存器表） | `simulators/sunspec/`（4 py + 4 model json） | `simulators/mqtt_compact/`（1 py，dry-run 零依赖） | `simulators/ocpp_charger/`（py + README + requirements + self-test） |
| **测试** | `ModbusRtuCodecTest` / `RealDeviceModbusFrameTest` / `ProtocolSpiIT` | `SunSpecCodecTest` / `SunSpecSpiIT` / `src/test/resources/sunspec/test-frames.txt` | `MqttCompactFrameTest` / `PayloadCompressionUtilTest` / `MqttCompactInboundIT` | `OcppMessageTest` / `OcppDispatcherIT` / `OcppHandshakeIT` / `OcppBillingBridgeIT` |
| **主文档** | `docs/protocol/PROTOCOL-STANDARDS.md` §1-3、§5 + `docs/protocol/protocol-spi.md`（旧） | `PROTOCOL-STANDARDS.md` §6（A）/ §7（B） | 仅模拟器 docstring，主文档未覆盖 | `OCPP-INCREMENTAL-DESIGN.md`（56KB，最新且详尽）+ `PROTOCOL-STANDARDS.md` §8 |

### 3.2 一致性判断

- **一致的部分**：入站三链路（Modbus/华为/SunSpec/MQTT）真正共享同一 SPI + Registry + TelemetryService，新增协议零配置接入；失败策略统一 fail-closed；每条链路都有对应测试类与模拟器；OCPP 虽独立但复用设备/密钥/遥测/计费四项既有能力，且书面解释为何不强行统一。
- **不一致且有代价的部分**：
  1. `OcppDispatcher` 与 `ProtocolRegistry` 是同构注册表（构造收集 Bean / 重复即启动失败 / size() 自检），但两套独立实现，无共用抽象——目前仅 2 处，提取抽象收益尚小，属"可接受的刻意重复"，建议登记而非立即重构。
  2. 点位/模型定义存在双份事实源：SunSpec 4 个 model JSON 在后端与模拟器逐字节相同；华为 12 点寄存器表在 Java 与 Python 各一份（详见 P1-03）。
  3. MQTT 配置位于顶层 `mqtt:`，与 `energy.ocpp` 不同层级；同类帧长上限分别在 `mqtt.max-packet-bytes` 与 `energy.ocpp.max-frame-bytes` 定义（同为 65536），见 P2-02。
  4. 模拟器目录四套风格，只有 OCPP 具备 README + requirements + self-test 完整三件套，其他三套靠 docstring，见 P2-01。

---

## 四、分层边界细节证据

| 检查项 | 结论 | 证据 |
|---|---|---|
| controller → mapper | 整体零命中，**OCPP 例外** | `ocpp/OcppAdminController.java:46-48` 注入 3 个 Mapper；`:137,161,170,181` 直接 `selectList/selectOne/selectCount`；`OcppCommandController.java:12` 亦注入 Mapper |
| service → web | 无反向依赖 | `**/service/**/*.java` 扫描 `jakarta.servlet` / `org.springframework.web` / `*.controller` 零命中 |
| Mapper XML vs 注解 | 无混用 | `resources` 下 `*Mapper.xml` = 0 |
| 模块环 | 当前无环（冻结账本 0 字节） | `ModuleDependencyArchTest.java:23-26` + `archunit-violations/55090cd2-…`（0 B）；注意类注释 `:13-15` 仍描述"存在四模块环"，已过时 |
| SPI 实现散落 | 接口集中在 `common/spi`（4 个）与 `iot/protocol`；实现就近 | `common/spi/` = DeviceKeyAdmin / DeviceKeyVerifier / TenantModuleProvider / VisibleSitesProvider；`VisibleSitesProviderImpl` 在 site 域内（`TECH-DEBT.md` 记录用于断 site↔system 环） |
| 包深度 | 最深 9 段，可接受 | `com/energy/system/service/impl`、`com/energy/device/thingmodel/mapper`、`com/energy/common/observability/logdiag` |
| 包过大 | 2 处明显 | `com/energy/system` 约 72 类；`com/energy/ocpp` 40 类，其中 **18 个平铺在根包**（controller 2、service 7、endpoint、dispatcher、validator、registry 等），子包仅 config 2 / entity 4 / handler 12 / mapper 4 |
| 空目录残留 | 2 个 | `com/energy/iot/ota/mapper`、`com/energy/iot/shadow/mapper`（find -type d -empty）；`backend/archunit_store/` 亦为空 |

---

## 五、问题清单（按 P0/P1/P2 分级）

### P0（严重 · 影响交付结构完整性）

**P0-01　顶层存在 130MB 完整项目快照目录 `13-logdiag-2/`**
- 证据：`13-logdiag-2/` 939 文件、`du -sh` = 130M，自带 `.git/`，含 backend（含 target jar）、frontend（含 dist zip）、mobile、docs、k8s、deploy 全量副本；`git status` 显示 `?? 13-logdiag-2/`。与 live 版对比：`ProtocolCodec.java` 逐字节相同，docs 仅少 4 个新文档（OCPP-INCREMENTAL-DESIGN / PROTOCOL-STANDARDS / AMOUNT-SEMANTICS / capacity/），说明是稍早时间点的整份复制。
- 影响：仓库体积与审计面翻倍；构建/扫描/检索工具易误扫旧代码；出现两份"真相源"，新人无法判断哪份有效。
- 建议动作：确认为一次性诊断产物后移出仓库或删除，并在 `.gitignore` 增加对应规则；若需保留快照，移入受控的 `docs/archive/` 且仅保留文档。

**P0-02　核心交付模块未纳入版本控制**
- 证据：`git status --short` 显示 `?? backend/src/main/java/com/energy/ocpp/`（40 文件）、`?? backend/src/main/resources/ocpp/`（128 schema）、`?? sunspec/`、`?? V86__…V92__`（7 迁移）、`?? HuaweiSun2000Codec.java / SunSpecCodec.java / PayloadCompressionUtil.java / SunSpecModelCatalog.java`、`?? simulators/`、`?? scripts/`。
- 影响：当前工作区能跑全量门禁，但克隆后 OCPP、SunSpec B 方案、MQTT 压缩短码、计量幂等迁移全部缺席——"结构完整"仅存在于本地，无法交付/复现。
- 建议动作：收尾前确认并 `git add` 上述路径；CI 增加"关键路径存在性"检查（如 ocpp 包、V91/V92、simulators/）防再次漏提交。本次审查未执行任何 git 写操作。

### P1（重要 · 影响可维护性与可信度）

**P1-01　主干文档滞后于代码，架构视图失真**
- 证据：
  - `README.md:96,170` 仍写 "Flyway 至 V89 / 执行 V1→V89"，实际已有 V90（物模型版本化点位）、V91（OCPP CSMS 四表）、V92（OCPP 计费桥接）；`README.md:239-240` 写 UT 486 / IT 318，与历史全量门禁 568 / 363 不符。
  - `docs/architecture/ARCHITECTURE-OVERVIEW.md`（版本 2026-11-05）全文检索 `OCPP|SunSpec|短码|压缩` 仅命中"激活码短码""TimescaleDB 压缩"两处，**未覆盖任何新增协议链路**，且 README 文档索引（`:252-258`）未收录 `PROTOCOL-STANDARDS.md`、`OCPP-INCREMENTAL-DESIGN.md`、`adr/`。
  - `docs/protocol/protocol-spi.md:3,12-15,48-57` 仍以 M2.1/M2.2 为现状，仅描述 2 个 codec、并称旧 `ProtocolDecoder` 仍在；实际已有 5 个 codec，旧 SPI 全库仅剩注释引用（`ProtocolCodec.java:12-15`、`MqttJsonCodec.java:27`），类已删除。
  - `simulators/sunspec/gateway.py:3-4` 注释称"后端零改动，若验证通过再考虑方案 B"，而方案 B `SunSpecCodec` 已实现并有 IT。
- 影响：按文档理解系统的人会画出错误的架构图；审计/交接成本上升；旧 SPI 描述会误导扩展者。
- 建议动作：以 `PROTOCOL-STANDARDS.md`（2026-11-25，含 §6/§7/§8）为协议现状事实源，更新 README 版本/数量与文档索引；在 ARCHITECTURE-OVERVIEW 增补"协议接入"一节；清理 ProtocolCodec / MqttJsonCodec / sunspec gateway 的过时注释；为 protocol-spi.md 标注"历史设计（M2.1）"并链接新文档。

**P1-02　TECH-DEBT 与 TECH-DEBT-ARCHIVE 拆分未去重**
- 证据：`TECH-DEBT-ARCHIVE.md` 共 44 行，其中 **41 行（93%）与 `TECH-DEBT.md` 逐行相同**；两者开头均为"## 本期已还"且首条"十维度走查实施批"文本一致。`TECH-DEBT-ARCHIVE.md:3` 自称"只含已偿还债项"，但 `TECH-DEBT.md` 仍保留同一批条目。
- 影响：债项状态双源，任一侧更新都会造成另一侧失真；归档失去"归档"意义。
- 建议动作：主账本只保留未偿/本期债，将移出的条目**从主账本删除**；或在 archive 顶部明确标注"镜像快照，不再维护"并停止新增。

**P1-03　协议点位/模型定义双份事实源，无一致性守卫**
- 证据：
  - SunSpec：`backend/src/main/resources/sunspec/models/model_{1,101,103,203}.json` 与 `simulators/sunspec/models/` 同名 4 文件 `cmp` 逐字节 IDENTICAL；metric 映射又在 `iot/protocol/SunSpecCodec.java:48-57` 的 `BUILTIN`（7 条）与 `simulators/sunspec/gateway.py:38-46` 的 `METRIC_MAP`（7 条）各写一份。
  - 华为：`iot/protocol/HuaweiSun2000Codec.java:58-70` 的 `BUILTIN` 12 点（scale 写法）与 `simulators/huawei_sun2000/points.py:61-74` 的 `POINTS` 12 点（gain 写法）各写一份。
  - 当前数值一致（逐项核对 32064/32080/32085/32087/37113 等均匹配），但没有任何测试锁定一致性。
- 影响：固件升级、点位修正或单位口径调整需双改；一处漏改会让模拟器验证通过而真实设备解析错误，直接波及金额/告警。
- 建议动作：沿用项目已有的"JSON 权威定义"做法（SunSpec model json 已在 backend resources），把两份点位表抽为单一 JSON 事实源供 Java/Python 共读；过渡期至少加一条跨语言一致性测试（读 JSON 与 Java BUILTIN / Python POINTS 对拍）。

**P1-04　OCPP 控制器直连 Mapper，破坏全局分层惯例**
- 证据：`ocpp/OcppAdminController.java:46-48` 注入 `OcppChargePointMapper`、`OcppMessageReceiptMapper`、`OcppTransactionMapper`；`:137,161,170,181` 直接执行 `selectList/selectOne/selectCount`；`OcppCommandController.java:12` 亦注入 `OcppChargePointMapper`。对照：全项目其他 controller 的 mapper import 扫描为 0 命中；同文件中绑定列表已经走 `OcppDeviceBindingService.page()`（`:65`）。
- 影响：查询逻辑绕过 service，租户守卫/审计/缓存策略future 难以统一施加；与"controller 不碰 DB"的项目惯例相悖；ArchUnit 现有规则只查模块环，不覆盖此约束。
- 建议动作：将 4 处查询下沉到 `OcppDeviceBindingService` / 新增 `OcppQueryService`，controller 只编排；可在 `WriteEndpointGuardTest` 同目录增加"controller 不得依赖 mapper"的 ArchUnit 规则固化。

**P1-05　OCPP 根包过大且层次扁平**
- 证据：`com/energy/ocpp` 共 40 个 Java 文件，其中 18 个平铺在根包，混合 controller（2）、service（7）、端点、分发器、schema 校验、会话注册、日志脱敏、错误映射、消息模型、回执等；子包仅 config(2)/entity(4)/handler(12)/mapper(4)。同类问题：`com/energy/system` 约 72 类。
- 影响：新协议接入者需在根包 18 个类中辨认职责；与同项目 device 域（controller/service/entity/mapper/thingmodel/lifecycle 分明的子包）风格不一致。
- 建议动作：在不改包外可见 API 的前提下拆 `ocpp/endpoint/`、`ocpp/service/`、`ocpp/support/`；`system` 模块单列后续重构项，本期不动以免扩散。

### P2（一般 · 工程整洁与长期维护）

**P2-01　模拟器/脚本结构不统一，构建产物与空目录残留**
- 证据：`simulators/ocpp_charger/` 有 README + requirements.txt + `--self-test`，其余三个仅靠 docstring，`mqtt_compact/` 单文件；`simulators/sunspec/__pycache__/`（3 个 pyc）与 `scripts/__pycache__/`（3 个 pyc）留存，`.gitignore` 无 `__pycache__/` 或 `*.pyc` 规则；`com/energy/iot/ota/mapper`、`com/energy/iot/shadow/mapper`、`backend/archunit_store/` 为空目录（且 `docs/protocol/protocol-spi.md:4` 仍把 Shadow/OTA 写作"后续批次"）。
- 影响：复现步骤不统一；空目录暗示未完成能力，易被误读为已交付。
- 建议动作：为 4 个模拟器统一 `README.md + requirements.txt + --self-test` 三件套；gitignore 补 `__pycache__/` 与 `*.pyc`；删除空包与空目录，或在其内放置明确的 `package-info.java` 说明状态。

**P2-02　配置层级不对称，同语义上限分散定义**
- 证据：`application.yml` 的 `energy:` 块（:81-202）按域组织良好（ocpp/cluster/telemetry/strategy/ai/notify/logdiag/bus/billing/simulator），但 MQTT 配置独立在顶层 `mqtt:`（:203-218）；帧上限分别在 `energy.ocpp.max-frame-bytes`（:84，默认 65536）与 `mqtt.max-packet-bytes`（:205，默认 65536）定义。
- 影响：运维需要在两个层级找同类参数；改一处不改另一处会造成" MQTT 与 OCPP 帧上限一致"的隐含假设失效。
- 建议动作：评估将顶层 `mqtt:` 收编为 `energy.mqtt:`（保留旧键别名过渡），或至少在两处加交叉注释说明同值约定。

**P2-03　前端 api/components 平铺文件偏多，无 types 目录**
- 证据：`frontend/src/api/` 39 个 .ts 全部平铺（含 `realtime.spec.ts`、`request.spec.ts`）；`frontend/src/components/` 14 个 .vue 平铺 + 6 个按域子目录，风格混杂；无 `src/types/` 目录，接口类型内联在 api/*.ts。
- 影响：定位成本随文件增长上升；类型与 API 函数耦合，跨模块复用困难。
- 建议动作：按域（device/energy/billing/admin/ocpp…）分组 api；把共享 DTO 抽到 `src/types/`；该问题不影响当前构建，可随前端迭代渐进处理。

**P2-04　文档命名与组织易混淆**
- 证据：`docs/operations/HORIZONTAL-SCALE.md`（部署手册）与 `docs/operations/HORIZONTAL-SCALE-PLAN.md`（v4.1 批次计划）命名相近但职责不同（后者 :3 明确引用前者，实际不重复）；docs 根混排 `PLAN-*`（3 篇）、`archive-*`、`adr/`（6 篇）、`capacity/`（1 篇）、`handbook.html`；`backend/docs/revenue-reconciliation.md` 与 `docs/` 分离；`README.md:252-258` 文档索引不完整。
- 影响：检索成本，无功能风险。
- 建议动作：建立 `docs/adr/`、`docs/plans/`、`docs/archive/`、`docs/capacity/` 四类固定子目录并补全索引；`backend/docs/` 单篇迁入主 docs 或说明其就近原因。

---

## 六、结构完整性结论

**SCORE: 7/10**（仅适用于上述快照时点；当前状态见顶部「历史快照补记（2026-11-26）」）

**一句话判断**：后端分层、协议 SPI、模块无环守卫与前端页面一致性构成扎实的骨架（尤其 OCPP 独立闭环有充分书面论证），但 130MB 快照污染、核心模块未入库、主干文档与代码脱节三处结构性问题使"当前工作区可运行"与"仓库可交付复现"之间出现实质落差，完成 P0 两项与 P1-01 后可达 8.5 分以上。

> 审查边界声明：本报告仅评估**内容结构**（目录/包/分层/文档组织），未评估业务逻辑正确性、性能与测试质量；所有文件计数基于审查时点的工作区快照；未执行任何写操作（除本报告落盘）。

---

*附：本报告由只读审查生成，如需针对某条问题补充逐文件调用链或修复影响面评估，可继续深入。*
