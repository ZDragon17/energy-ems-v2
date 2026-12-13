# EMS 监控接入（R07）

## 交付物

| 文件 | 作用 |
|---|---|
| `prometheus.yml` | 抓取配置：抓 `energy-admin:8082/actuator/prometheus`，加载告警规则 |
| `alerts.yml` | 最小告警集（9 条）：遥测丢弃/冲刷失败/水位/Redis 降级/总线死信/计费失败/策略跳过/实例不可达/MQTT 断连 |
| `rules-test.yml` | `promtool test rules` 用例：每条规则各覆盖「触发 + 不触发」，并含「全 0 无流量零误报」用例 |
| `grafana-dashboard.json` | Grafana 面板（导入即可用）：遥测/计费/策略/告警/运行态 |

## 本地复现

```bash
# 1) 放开管理端点暴露面（默认仍是 health，此处为监控显式放开）
#    .env 中：MANAGEMENT_EXPOSE=health,info,metrics,prometheus
# 2) 起监控 profile（prometheus 只在 compose 内网可达，不映射宿主端口）
docker compose --profile monitoring up -d prometheus
# 3) 校验规则（本地无 promtool 时用 CI 同款镜像）
docker run --rm --entrypoint /bin/promtool -v "${PWD}/deploy/monitoring:/etc/prometheus:ro" -w /etc/prometheus \
  prom/prometheus:v2.53.0 check rules alerts.yml
docker run --rm --entrypoint /bin/promtool -v "${PWD}/deploy/monitoring:/etc/prometheus:ro" -w /etc/prometheus \
  prom/prometheus:v2.53.0 test rules rules-test.yml
```

CI 的 `monitoring-rules` 作业运行上述校验。规则回归会阻断镜像发布。需要同时阻断合并时，在仓库规则中把此作业设为必需检查。

## 生产接入

1. **暴露面**：生产默认 `application-prod.yml` 只暴露 `health`；启用监控时由部署环境变量放开
   （`MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE=health,info,metrics,prometheus`）。
   管理端点**不经 nginx**（`deploy/nginx.conf` 显式对 `/actuator` 返回 404），
   由 Prometheus 在内网直连后端端口抓取。
2. **网络边界**：Prometheus 实例须与后端同内网；抓取端口不映射到公网入口。
3. **告警路由**：本目录只提供规则，不含 Alertmanager 路由——告警接收渠道（企微/邮件等）
   属部署侧配置，按现场渠道接入 `alertmanagers:` 段。
4. **阈值基线**：当前阈值取自 dev/试点量级（15s 抓取、窗口 5–30 分钟）。上生产前应按
   试点基线复核一次，尤其是缓冲水位（默认容量 20000，见 `energy.telemetry.buffer-capacity`）。

## 埋点来源

规则引用的指标全部由 `BusinessMetrics` 注册（Micrometer → Prometheus，点转下划线、
Counter 追加 `_total`）：

- `energy_telemetry_received_total{source}` / `energy_telemetry_dropped_total`
- `energy_telemetry_buffer_usage`（Gauge）
- `energy_telemetry_redis_degraded_total{cause}`
- `energy_telemetry_bus_deadletter_total`
- `energy_billing_job_total{jobType,result}`（R07 补埋点：此前计费失败只落日志，监控无信号）
- `energy_strategy_evaluated_total` / `energy_strategy_eval_skipped_total{reason}`
- `energy_alert_triggered_total{level}` / `energy_realtime_clients` / `energy_mqtt_connected`
