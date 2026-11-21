# 生产日志与故障定位

日志的验收目标：用户给出一次报障编号后，能查到请求入口、结果、耗时、执行身份和真实异常；后台故障能查到任务与业务对象。进程突然消失时，能沿容器、JVM、宿主机继续取证。

## 先找到哪一份日志

| 线索 | 查哪里 | 能回答什么 |
| --- | --- | --- |
| 前端错误提示的 `trace=` 或响应头 `X-Trace-Id` | `energy-ems.log` 按完整 traceId 检索 | 请求接口、HTTP 状态、耗时、身份及同次请求的异常 |
| 无报障编号，有故障时间 | `energy-ems-error.log`，同时看主日志前后文 | ERROR 汇集与完整异常堆栈 |
| 后台任务失败 | 主日志中的 `task`、`runId`、siteId/jobId 等字段 | 同一轮任务及具体业务对象 |
| 谁修改了业务数据 | `sys_operation_log` 审计表 | 动作、用户、脱敏参数；异步写入，尽力而为 |
| 服务启动失败或进程直接退出 | 容器 stdout/stderr、退出状态、JVM fatal error 文件、宿主机日志 | Spring 启动错误、Java OOM、JVM 崩溃、系统杀进程 |

ERROR 文件是主日志的子集，不是另一条业务链路。一次故障可以产生异常事件和请求结束摘要，两者靠 traceId 关联。业务审计表不承担应用故障取证。

```mermaid
flowchart LR
    U[前端请求] --> T[请求入口：确定 traceId]
    T --> B[业务执行与异常处理]
    B --> R[响应携带 X-Trace-Id]
    R --> F[5xx 提示展示报障编号]
    B --> L[应用日志：身份、结果、完整异常]
    T --> L
    L --> M[主日志与控制台]
    L --> E[ERROR 汇集文件]
    B --> A[异步业务审计]
    A --> D[审计表]
    A -->|写失败或队列满：沿用 traceId| L
    J[后台任务：独立 runId] --> L
```

## 字段与级别

生产控制台、主文件和 ERROR 文件使用相同格式：完整时间与时区、级别、app、instance、pid、thread、traceId、runId、task、tenantId、userId、httpMethod、path、完整 logger 名、消息和异常堆栈。无对应上下文时字段为 `N/A`。开发控制台保留配色，完整 traceId 也可直接复制。

- 请求摘要只记录 method、path（不含 query）、HTTP 状态和耗时。成功 INFO、预期 4xx WARN、5xx ERROR；高频遥测成功可降为 DEBUG。摘要不记录请求/响应体、认证头或其他请求头。
- 参数校验、未登录、权限拒绝等预期 4xx 通常不打印堆栈。系统异常、依赖故障和业务异常中的 5xx 打印 ERROR 及完整 throwable，包括 cause 和栈帧。响应给用户的文案仍由统一异常处理器控制。
- 响应已提交不等于客户端断连。真实系统异常即使发生在流式输出后，也必须保留错误；确定的连接断开用 WARN，避免把正常断连刷成系统故障。
- 当前 OTel span 的 traceId 优先；未接入追踪时校验并复用上游 `X-Trace-Id`，否则生成 32 位十六进制 ID。前端优先展示响应头里的 ID；网络或网关错误只有请求 ID 时，未必能在应用日志查到，需结合代理日志。
- 异步/SSE 的初次线程返回只代表异步开始，不能当成连接已成功结束。异步开始事件与异步故障分别查找，不能用初次响应耗时衡量连接生命周期。

日志上下文独立于权限上下文。异步审计只传递日志 MDC，不把请求的租户权限状态复制给后台线程；线程用完后恢复原 MDC。后台任务使用独立 runId 关联一轮执行，保留已有观测 traceId。REQUEST/ASYNC 分发各自恢复 MDC；异步再分发的 `dispatchMs` 只衡量该次分发，不是完整 SSE 连接耗时。

当前统一事件入口：

| 事件 | 含义与查询方法 |
| --- | --- |
| `http.request.completed` | 普通 API 请求的状态、耗时；按 traceId 接上服务日志 |
| `http.request.async.started` / `http.request.async.dispatched` | 异步开始 / 再分发；不据此判断整个连接成功 |
| `http.request.chain.failed` | 过滤器链自身故障（非业务处理器异常）；请求未到处理器即失败时按 traceId 查此事件 |
| `req.unhandled.error` / `req.error.after.commit` | 未处理系统异常 / 响应提交后的真实异常；保留 throwable |
| `req.business.failed` / `req.business.rejected` | 业务异常按严重度分流：failed 保留完整 throwable 与 cause，rejected 是预期拒绝（无堆栈） |
| `req.client.aborted` | 响应写出阶段客户端断开；确定断连用 WARN，不代表服务端故障 |
| `dependency.redis.unavailable` | 异常类型链确认的 Redis/Lettuce 故障；SQL 超时不会归到这里 |
| `auth.login.succeeded` | 成功登录锚点，只带租户、用户 ID |
| `audit.write.failed` / `audit.build.failed` | 审计构造或写入失败；在主日志按请求 traceId 找，不依赖审计库仍可用 |
| `audit.write.dropped` / `audit.shutdown.*` | 队列拒绝或关闭未排空；有原因和计数，不能认为审计完整 |
| `billing.schedule.*` / `strategy.evaluation.*` / `telemetry.aggregate.refresh.*` | 已补齐的后台任务入口；按 runId 查查询失败、单站失败和汇总 |

审计队列容量为 1000，满时拒绝新记录并报 ERROR，业务请求不等待数据库。正常关闭最多等待 5 秒排空；超时会尝试中断并报告待处理数量。进程被强杀时仍可能丢失队列记录。审计 JSON 按大小写及下划线/连字符归一后的敏感键递归脱敏，覆盖密码、token、Authorization、API key 等；不能据此推断任意自由文本都已脱敏。

## 文件位置与保存策略

默认目录 `logs/` 相对 JVM working directory；设置环境变量 `LOG_PATH` 可改成绝对目录。IDEA 后端的 working directory 若为 `backend`，文件在 `backend/logs/`。生产 Docker 镜像默认 `/app/logs`。

| 文件 | 活动文件 | 归档策略 |
| --- | --- | --- |
| 主日志 | `energy-ems.log` | 按天、单文件约 100MB 轮转；最多 30 天归档，归档总量 5GB |
| ERROR 日志 | `energy-ems-error.log` | 按天、单文件约 100MB 轮转；最多 30 天归档，归档总量 2GB |
| JVM fatal error | `hs_err_pid*.log` | JVM 直接写入，**不受 Logback 轮转控制**，需单独归档/清理 |

容量上限针对归档，不包含当前活动文件；清理随轮转异步进行。预留额外空间并监控磁盘，不能把 7GB 当作整个目录的严格即时上限。归档容量先耗尽时，实际保留时间会短于 30 天。

Compose 的 `app_logs` 命名卷挂到 `/app/logs`，应用容器重建时保留；`docker compose down -v` 会删除命名卷。生产控制台同时按 Docker `json-file` 的 20MB × 5 轮转。卷只能抵抗容器重建，不能抵抗宿主机损坏；多实例或跨主机查询应由运维将 stdout/日志送往现有集中日志平台，本项目不内置 ELK/Loki。

现有 `k8s/energy-admin.yaml` 没有应用日志 PVC，Pod 内 `/app/logs` 随 Pod 丢失；K8s 应通过集群日志采集保存 stdout，并用 `kubectl logs --previous`/Pod events 查重启前线索（节点轮转和 Pod 删除会限制可用历史）。如需保留 JVM fatal error 文件，需由该集群按存储策略挂载持久目录；本次 Compose 卷配置不自动覆盖 K8s。

日志含用户、租户标识和内部实现信息，应限制读权限、保留周期和对外分享范围。请求摘要不输出输入快照；现有审计参数另按敏感键脱敏。完整第三方异常消息可能包含 SQL 或解析上下文，不能声称自动消除了任意敏感输入，分享故障日志前需复核。Heap dump 默认不启用，其中可能含会话和密码等内存数据。

## 报障后的查询顺序

1. 复制前端提示的完整 `trace=`；浏览器 Network 中也能读取响应 `X-Trace-Id`。确认故障时间和所用环境。
2. 在主日志搜索完整 traceId，先看请求摘要，再看同 ID 的 ERROR 和完整 cause。摘要给出结果，栈里的第一处项目代码通常指出失败位置，最底层 cause 解释依赖原因。
3. 后台任务从 ERROR 中取 runId/siteId/jobId 等字段，回到主日志查看本轮上下文和其他对象是否继续执行。不要把“任务启动”当作“任务成功”。
4. 如果完全查不到该请求，查看代理日志、容器状态和启动日志；请求可能没有到应用，或进程在写日志前已退出。

容器常用命令（只读）：

```sh
# 当前和最近启动/退出的 stdout/stderr：最近 30 分钟，保留时间戳
docker compose logs --since 30m --timestamps energy-admin
# 应用进程还在时，在持久目录检索；历史文件需要同时搜索轮转文件
docker compose exec energy-admin sh -c 'grep -F "完整TRACE_ID" /app/logs/energy-ems*.log'
# 退出原因：OOMKilled=true 与普通非零退出码应分别处理
docker inspect energy-admin --format '{{json .State}}'
```

应用镜像使用 `exec java` 接收 SIGTERM；Compose 留出 30 秒停止窗口，供 Spring 执行关闭回调。正常停止与 SIGKILL 的日志完整性不同。

## 三种“崩溃”分别处理

| 故障类型 | 应有证据 | 边界与下一步 |
| --- | --- | --- |
| 请求抛异常，JVM 仍运行 | ERROR 堆栈 + traceId 请求摘要 | 按接口、身份和 cause 还原；客户端只得到安全文案 |
| JVM 内部 fatal error / Java 堆 OOM | stderr；fatal error 时通常有 `hs_err_pid*.log` | 生产 Docker 镜像默认 `-XX:ErrorFile=/app/logs/hs_err_pid%p.log`、`-XX:+ExitOnOutOfMemoryError`。Java OOM 不保证生成 hs_err；检查内存趋势与退出状态 |
| 宿主机/容器 OOMKill、SIGKILL、断电 | Docker/K8s 退出状态、宿主机内核或平台事件 | 应用无法保证写最后一条日志。查 `OOMKilled`、`journalctl -k`/平台事件；已有文件也可能在最后时刻未刷盘 |

如需堆快照，应在确认磁盘空间和访问权限后，显式追加 `-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/app/logs`，不要覆盖原有诊断参数。快照清理与权限由运维单独管理，不能通过普通日志检索服务公开。

## 验收与限制

本次代码测试应覆盖：正常/失败请求的摘要与级别，完整异常栈，客户端断连与已提交响应的区别，Redis 与数据库超时分类，服务端 traceId 在前端普通及导出错误中的展示，线程复用的 MDC 清理，审计队列丢失可见性。真实 Logback 配置在独立 JVM 与临时目录写入主日志和 ERROR 文件，避免污染其他测试的全局配置。

配置审查不等于生产演练。若本机无 Docker，则容器重建保留日志、停止信号和 OOM 场景未做实机验证；上线前应在预发完成相应演练。未部署变更的运行进程不会自动采用新的 Java 代码和 JVM 参数。

## 只读日志诊断与站外出口（MCP 风格）

日志已经结构化落盘，但排障时仍需要把「按 traceId 找日志 → 识别高频错误 → 给出根因线索」做成可复用能力。新增 `energy.logdiag.*` 是**默认关闭**的只读诊断模块，不是无条件公开的日志查询接口：

```text
外部 agent / 运维
   │  MCP 风格工具描述 GET /api/system/logdiag/tools
   │  诊断 POST /api/system/logdiag/diagnose {traceId?,runId?,task?,level?,contains?,start?,end?,limit?}
   ▼
LogDiagController（SUPER_ADMIN + 平台管理模块 + 启动期模块规则覆盖）
   ▼
LogDiagService（仅允许白名单文件、只读、限量扫描）
   ├─ 过滤：traceId / runId / task / 级别 / 关键词 / ISO-8601 时间窗
   ├─ 归纳：event=* 与 throwable=* 计数、PLAYBOOK 根因线索
   └─ POST /api/system/logdiag/egress/send → LogDiagEgress → 企业微信/通用 webhook
                                                （只推送 renderSummary 压缩摘要，不转发原始日志行）
```

关键点：

- **只读边界**：仅扫描 `energy.logdiag.directory` 下匹配 `energy-ems*.log` / `energy-ems-error*.log` 的常规文件；不接收路径参数，不解析 body/header/cookie；关键词只做字面匹配；扫描受 128MB / 100 万行 / 单条 2000 字符 / 单次最多 200 条限制。
- **默认关闭**：`energy.logdiag.enabled=false`；即使开启，`energy.logdiag.egress-enabled=false` 仍挡住出站。出口地址需另配 `energy.logdiag.egress.webhook-url`，由 `OutboundUrlGuard` 每次发送前做 SSRF 校验（默认拒绝本机/内网），禁用重定向，5 秒超时。
- **权限**：`GET /tools`、`GET /egresses`、`POST /diagnose`、`POST /egress/send` 都要求 `SUPER_ADMIN` + `admin` 平台模块，并在 `/api/system/**` 启动覆盖规则内；不是租户自助 API。
- **企业微信接入**：把 webhook-url 配成企业微信群机器人的地址，`format=markdown` 即按机器人 markdown 消息格式发送；其他 agent 回调可用 `format=text`（仅实现企业微信协议，不承诺钉钉兼容）。`X-Webhook-Secret` 用于接收方校验来源，密钥不回显。
- **agent 接入**：`GET /tools` 返回工具名、用途和输入字段；外部 agent 可读描述后直接调用 `/diagnose`，无需新增 MCP SDK。若需要真正的 MCP 传输层，应放在独立网关做协议转换，不要把裸日志读接口直接暴露到公网。
- **诊断是线索**：PLAYBOOK 对 Redis 降级、响应已提交、审计队列丢弃/落库失败、计费/策略任务失败给建议；异常类型聚合后按同 traceId/runId 查完整堆栈，最终结论仍需人工确认。
- **摘要外发**：`/egress/send` 只接受诊断条件（egress/title/query），摘要由服务端 `renderSummary` 生成后外发，不接受请求方自由文本透传，防 webhook 被当作任意消息中继。`renderSummary` 仅含 scanId、扫描量（文件/行数）、匹配与错误事件计数、截断提示、最多 5 条 PLAYBOOK 线索（PLAYBOOK 命中事件不受 top20 高频截断影响）与固定结尾行；不含原始消息串或请求凭据。
- **文件边界**：仅扫描配置目录下文件名匹配白名单的常规文件；`toRealPath()` 做真实路径 containment，拒绝符号链接/`../` 逃逸，文件名 glob 是字面匹配（非正则，防 ReDoS）。
- **外部 agent 认证**：入站接口保持内网 + SUPER_ADMIN；外部 agent 若需调用必须经独立网关做凭证转换/最小权限，不要共享超级管理员令牌。企业微信 webhook URL 中的 `key=` 属于密钥，配置/文档/日志均不得回显；`GET /egresses` 仅返回出口名与 enabled 状态。

配置样例（`application.yml` 或环境变量）：

| 配置 | 默认 | 作用 |
| --- | --- | --- |
| `ENERGY_LOGDIAG_ENABLED` | `false` | 日志只读诊断总开关 |
| `LOG_PATH` | `logs` | 日志目录，须与 Logback 的 `LOG_DIR` 一致 |
| `ENERGY_LOGDIAG_EGRESS_ENABLED` | `false` | 站外推送总闸 |
| `ENERGY_LOGDIAG_WEBHOOK_URL` | 空 | 企业微信/agent 回调地址，空=不推送 |
| `ENERGY_LOGDIAG_WEBHOOK_SECRET` | 空 | 可选来源校验头 `X-Webhook-Secret` |

验证要点：`LogDiagServiceTest` 覆盖禁用默认、traceId/级别/关键词/时间窗过滤、事件与异常聚合、根因线索、错误时间格式、文件名 glob 白名单、低频 PLAYBOOK 事件不被 top20 淹没、摘要不外泄；`WebhookLogDiagEgressTest` 覆盖企业微信 payload、errcode 判定、长度截断、重定向拒绝与 SSRF 校验；`LogDiagRealLineFormatTest` 用真实 Logback 输出验证行格式；`LogDiagAccessIT` 实证非超管 HTTP 403。`POST /diagnose` 与 `POST /egress/send` 经 `@OpLog` 记操作日志（`GET /tools`、`GET /egresses` 只读不审计）；启动期 `ModuleCoverageValidator` 校验新增 4 个端点都登记了平台管理模块规则。开启前请确认日志保留策略与数据出境评估。
