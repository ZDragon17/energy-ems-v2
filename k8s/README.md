# K8s 部署（energy-ems）

与 `docker-compose.yml` 等价的 Kubernetes 部署清单。

## 文件结构

| 文件 | 内容 |
|---|---|
| `namespace.yaml` | 命名空间 `energy-ems` |
| `secret.yaml` | 凭据模板（DB/Redis/EMQX/MQTT 密码，真实值从 .env 注入） |
| `configmap-admin-env.yaml` | energy-admin 非敏感环境变量 |
| `configmap-emqx.yaml` | EMQX 配置（emqx.conf + emqx-auth.hocon，与 deploy/emqx/* 同源） |
| `configmap-web-nginx.yaml` | nginx 配置（与 deploy/nginx.conf 同源） |
| `postgres.yaml` | TimescaleDB StatefulSet + PVC 20Gi |
| `redis.yaml` | Redis 7 StatefulSet + PVC 5Gi |
| `kafka.yaml` | Kafka KRaft 单节点 StatefulSet + PVC 20Gi |
| `db-backup-cronjob.yaml` | 数据库备份 CronJob（每日 02:30 pg_dump `-Fc`，输出挂 `db-backup-pvc` 留存 30 天） |
| `db-backup-offsite-cronjob.yaml` | 异地副本 CronJob（每日 02:45 把当天 .dump + SHA-256 清单推到 S3 兼容对象存储异地保留 90 天；凭据走 Secret，未配置 `.env.example` 的 `OFFSITE_S3_*` 时不生效） |
| `db-backup-pvc.yaml` | 备份留存卷（5Gi RWO；集群无默认 StorageClass 时按需补 storageClassName） |
| `emqx.yaml` | EMQX 5 StatefulSet + PVC 5Gi + ConfigMap 挂载 |
| `energy-admin.yaml` | 后端 Deployment + Service（port 8080 → targetPort 8082） |
| `energy-web.yaml` | 前端 nginx Deployment + NodePort Service |
| `services.yaml` | 中间件 Services + Ingress |

## 前置条件

- Kubernetes 集群（Kind/Minikube/真机均可），默认 StorageClass 可用
- 镜像：
  - `energy-admin:latest` —— `cd backend && mvn verify && docker build -t energy-admin:latest .`
  - `energy-web:latest` —— `cd frontend && npm ci && npm run build && docker build -t energy-web:latest .`
    或直接用 CI 推送的 `ghcr.io/<repo>/energy-web:latest`（dist 已内嵌，无需 hostPath）
  - 其余镜像均为公共镜像（timescaledb/redis/kafka/emqx）
- 前端产物：CI 在 `npm run build` 后把 dist 打进 `energy-web` 镜像；本地自建同理，
  k8s 清单不再绑定任何开发机路径。

## 部署步骤

```bash
# 1. 注入凭据（二选一）
# 从 .env 直接生成：
kubectl create secret generic energy-ems-secrets -n energy-ems \
  --from-env-file=.env --dry-run=client -o yaml | kubectl apply -f -
# 或手工：
kubectl create secret generic energy-ems-secrets -n energy-ems \
  --from-literal=DB_PASSWORD=... \
  --from-literal=REDIS_PASSWORD=... \
  --from-literal=EMQX_DASHBOARD_PASSWORD=... \
  --from-literal=MQTT_USERNAME=energy-admin \
  --from-literal=MQTT_PASSWORD=...

# 2. 应用全部清单
kubectl apply -f k8s/

# 3. 等待就绪
kubectl wait --for=condition=ready pod -l app=energy-admin -n energy-ems --timeout=120s
kubectl wait --for=condition=ready pod -l app=energy-web -n energy-ems --timeout=120s

# 4. 访问
# 前端：http://<node-ip>:<nodePort>/ （kubectl get svc energy-web -n energy-ems 查端口）
# 后端直连：http://<node-ip>:30082/ （NodePort 由 K8s 分配，或经 Ingress）
# EMQX Dashboard：http://<node-ip>:<dashboard-nodeport>/ （18083 的 NodePort）
```

## 与 compose 的差异

| 项 | compose | K8s |
|---|---|---|
| 网络 | docker 内嵌 DNS | Service DNS（`postgres:5432` 等同名） |
| 端口映射 | 宿主端口直连（5432/6379/9092/1883/8082/80） | NodePort（energy-web/energy-admin）；中间件仅集群内 |
| 凭据 | .env 插值 | Secret + ConfigMap |
| 配置挂载 | bind mount 文件 | ConfigMap |
| 健康检查 | healthcheck | liveness/readinessProbe |
| 前端产物 | bind mount ./frontend/dist | 内嵌 dist 的 energy-web 镜像（nginx 配置仍由 ConfigMap 挂载） |

## 回滚

```bash
kubectl delete -f k8s/ -n energy-ems
# PVC 数据保留：StatefulSet 删除不自动删 PVC，需要时手动 kubectl delete pvc -n energy-ems
```

## 说明

- Service `energy-admin` port 8080 → targetPort 8082：容器内应用监听 8082（SERVER_PORT env），
  nginx 代理与 emqx-auth.hocon 回调指向 `energy-admin:8080`（Service 暴露端口）；
  仓库内 `deploy/emqx/emqx-auth.hocon` 与本目录 configmap-emqx.yaml 同源但端口随部署形态——
  compose 直连容器端口 8082，K8s 走 Service 端口 8080（见 configmap-emqx.yaml 头部说明）。
- Ingress 需要集群有 Ingress Controller（如 ingress-nginx），host 按实际域名修改。

## IEC104 接入（prod）

`MQTT_ENABLED=true` 时平台订阅 `energy/+/telemetry`；设备的 `protocol` 选 `iec104`
（向导「IEC 60870-5-104」，后端 `DeviceInstanceRequest` 白名单）后，上行二进制 APDU 经
`TelemetryInboundHandler` → `ProtocolRegistry` → `Iec104Codec.decode` → Kafka → 落库：

- `MQTT_PASSWORD` 必须与 `MQTT_USERNAME` 一起注入（见 `energy-admin.yaml`）。EMQX 的
  authn 回调把平台订阅连接当超级用户校验，缺密码则 MQTT 通道连不上，104 帧不通。
- `Iec104Session` 的收发序号按 SN 保存在单个应用实例中，IEC104 部署只启用一个 MQTT 入口。当前清单 `replicas: 1`。
- MQTT JSON 和 Modbus RTU 的双实例配置、迁移停写与验收步骤见 [双实例部署](../docs/HORIZONTAL-SCALE.md)。
- 本地演示可开 `SIMULATOR_MQTT_PUBLISH=true` + `ENERGY_SIMULATOR_ENABLED=true`（仅 dev）；
  prod 的 `energy.simulator.enabled` 硬编码 false，禁止伪造遥测毒化计费输入。
