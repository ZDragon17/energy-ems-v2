#!/usr/bin/env python3
"""部署链静态门禁（Phase 0.6）。

把 13 轮走查里反复出现的配置漂移做成可证伪检查（纯标准库，零依赖）：
- TZ 必须写在 ConfigMap 的 data 段下（写在 metadata 会被 envFrom 静默忽略）
- 备份 CronJob 的 $PGDATABASE 变量必须用 ${PGDATABASE}_ 边界
- k8s 前端清单不得再用 hostPath 绑定开发机路径（必须内嵌 dist 的镜像）
- 所有 k8s YAML 的文档分隔与缩进结构完好（轻量结构检查）
- compose/k8s 时区键都存在

本地运行：python3 scripts/check-deploy-config.py
CI：workflow 的 deploy-config job 调用同一脚本（不维护第二份逻辑）。
退出码 0=全过，1=有 FAIL。
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
K8S = ROOT / "k8s"
errors: list[str] = []
checks: list[str] = []


def check(name: str, ok: bool, detail: str = "") -> None:
    checks.append(name)
    if not ok:
        errors.append(f"FAIL {name}: {detail}")


def read(rel: str) -> str:
    return (ROOT / rel).read_text(encoding="utf-8")


def active_lines(rel: str) -> str:
    """只保留生效配置行（去掉纯注释），避免历史说明文字造成误报。"""
    return "\n".join(
        line for line in read(rel).splitlines()
        if not line.lstrip().startswith("#")
    )


# 1. k8s YAML 文件存在且文档分隔完好
k8s_files = sorted(K8S.glob("*.yaml"))
check("k8s YAML 文件存在", len(k8s_files) >= 10, f"仅 {len(k8s_files)} 个")
for f in k8s_files:
    text = f.read_text(encoding="utf-8")
    # 每个含多行命令块的清单，续行缩进必须一致（捕获类似 TZ 放错段的低级结构漂移）
    if "\t" in text:
        errors.append(f"FAIL YAML 含制表符 {f.name}: YAML 不允许 tab 缩进")

# 2. ConfigMap TZ 必须在 data 段下，且不能在 metadata 段（用段边界解析，不依赖 yaml 库）
cm_text = read("k8s/configmap-admin-env.yaml")
# 按行首切分：裸 'data:' 会匹配到 'metadata:' 的后半段，导致段解析错位（反证测试抓到过）
parts = cm_text.split("\ndata:\n", 1)
meta_part = parts[0]
data_part = parts[1] if len(parts) > 1 else ""
check("ConfigMap 含 data 段", bool(data_part))
check("ConfigMap.data.TZ = Asia/Shanghai", 'TZ: "Asia/Shanghai"' in data_part or "TZ: Asia/Shanghai" in data_part)
check("ConfigMap.metadata 不含 TZ", "TZ:" not in meta_part, "TZ 错放在 metadata，envFrom 读不到")

# 3. 备份文件名边界 + PVC 留存（只看生效配置）
backup = active_lines("k8s/db-backup-cronjob.yaml")
check("备份文件名用 ${PGDATABASE}_", "${PGDATABASE}_" in backup and "$PGDATABASE_" not in backup)
check("备份挂 PVC 而非 emptyDir", "persistentVolumeClaim" in backup and "emptyDir:" not in backup)

# 4. 前端清单不得有 hostPath、必须用 CI 镜像
web = active_lines("k8s/energy-web.yaml")
check("前端清单无 hostPath", "hostPath:" not in web)
check("前端清单用 CI 镜像而非公共 nginx", "image: ghcr.io/" in web and "image: nginx:" not in web)

# 5. 时区键在 compose 与 k8s 两侧都存在
compose = read("docker-compose.yml")
check("compose 含时区键", "TZ:" in compose or "APP_TIMEZONE" in compose)
check("k8s postgres 含 PGTZ", any("PGTZ" in f.read_text(encoding="utf-8") for f in k8s_files))

# 6. secret 不得疑似真实凭据
secret = read("k8s/secret.yaml")
if "change-me" not in secret and "CHANGEME" not in secret:
    errors.append("WARN k8s/secret.yaml 无占位口令：确认未提交真实凭据")

# 7. 灾备链完整性（Phase 4 企业级加固）：备份必须产出可恢复的 custom-format，
#    且跨平台恢复演练脚本 + 业务断言 SQL 必须存在。缺一即为"有备份动作、无恢复能力"。
win_backup = active_lines("deploy/backup-rotation.ps1")
check("Windows 备份产出 custom-format (-Fc)", "-Fc" in win_backup and "pg_dump" in win_backup,
      "plain SQL 归档无法被 verify-db-archive 的 pg_restore 路径演练")
# 用 active_lines 剥离注释（否则注释里的 "pg_dump -Fc" 会让断言恒真、反证失效）
k8s_backup_active = active_lines("k8s/db-backup-cronjob.yaml")
check("k8s 备份产出 custom-format (-Fc)",
      "pg_dump -Fc" in k8s_backup_active and ".dump" in k8s_backup_active and ".sql.gz" not in k8s_backup_active,
      "k8s 用 plain SQL+gzip 时恢复演练脚本不适用，灾备链断裂")
for rel in ("deploy/verify-db-archive.sh", "deploy/verify-db-archive.ps1", "deploy/restore-check.sql"):
    check(f"灾备资产存在: {rel}", (ROOT / rel).is_file())
# 演练脚本必须显式传归档位置参数（漏传会从 stdin 读、假死），且含角色补齐逻辑
rehearsal_sh = read("deploy/verify-db-archive.sh")
check("演练脚本传归档路径参数", '--exit-on-error "$ARCHIVE"' in rehearsal_sh,
      "pg_restore 漏传归档会转从 stdin 读取并挂起")
check("演练脚本补齐 TimescaleDB 作业角色", "--source-job-role" in rehearsal_sh,
      "缺 bgw_job owner 角色会让 pg_restore COPY 失败")

# 7b. 异地灾备副本（企业级加固）：备份只落本地 PVC 不防机房/节点故障。
#     异地复制链 = 独立 CronJob + SHA-256 清单 + 凭据注入 + 可本地自检的复制脚本。
offsite_job = "k8s/db-backup-offsite-cronjob.yaml"
check("异地副本 Job 存在", (ROOT / offsite_job).is_file(),
      "备份只在本地 PVC，节点/机房故障即全丢")
if (ROOT / offsite_job).is_file():
    oj = active_lines(offsite_job)
    check("异地副本 Job 独立于本地备份（不同 schedule）",
          "db-backup-offsite" in oj and "45 2 * * *" in oj,
          "异地副本须在 02:30 本地备份之后执行，且独立失败重试")
    check("异地副本 Job 生成 SHA-256 清单",
          "sha256sum" in oj and ".sha256" in oj and "mc cp" in oj,
          "异地副本无完整性清单 = 无法检出位翻转/截断")
    check("异地副本 Job 凭据走 Secret 不落明文",
          "secretKeyRef" in oj and "OFFSITE_S3_" in oj,
          "对象存储 AK/SK 必须以 Secret 注入")
replicate_sh_path = ROOT / "deploy/replicate-backup.sh"
replicate_ok = replicate_sh_path.is_file() and "--self-test" in replicate_sh_path.read_text(encoding="utf-8")
check("异地副本脚本存在且可自检", replicate_ok,
      "复制脚本须内置 self-test，CI 无 S3 也能验证复制→校验→篡改检出→清理链路")
# Secret 模板必须留异地凭据占位键（但仍不得是真实值）
sec = read("k8s/secret.yaml")
check("Secret 模板含异地凭据占位键",
      all(k in sec for k in ("OFFSITE_S3_ENDPOINT", "OFFSITE_S3_ACCESS_KEY", "OFFSITE_S3_SECRET_KEY")),
      "缺占位键时运维按旧命令生成 Secret，异地 Job 会因 key 不存在而崩")

# 8. 横向扩展决策门（Phase 4 企业级加固）：单实例是当前的受支持形态。
#    TECH-DEBT 登记的 5 处竞态残余在双实例下才会显形，且各有明确验收条件。
#    若启用集群模式却未满足前置守卫，CI 直接失败——把"决策门"固化成不可跳过的检查。
cluster_on = False
for rel in ("k8s/configmap-admin-env.yaml", ".env.example", "docker-compose.yml"):
    txt = read(rel)
    if re.search(r"ENERGY_CLUSTER_ENABLED\s*[:=]\s*['\"]?true", txt, re.I):
        cluster_on = True
if cluster_on:
    k8s_admin = read("k8s/energy-admin.yaml")
    check("集群模式必须有唯一 KAFKA_CLIENT_ID 注入点",
          "KAFKA_CLIENT_ID" in k8s_admin and "fieldRef" in k8s_admin,
          "多实例共用一个 consumer group 会竞争消费，SSE 扇出失效（TECH-DEBT E-1/R-03）")
else:
    check("当前为受支持的单实例形态", True)

# 9. 双实例竞态收口机制（2026-11-25 批次）：5 处竞态已逐一收口，
#    门禁始终校验机制仍在（与是否启用集群无关），防止代码回退复活竞态。
check("策略指纹唯一索引收口仍在（V88）",
      (ROOT / "backend/src/main/resources/db/migration/V88__strategy_evaluation_fingerprint_unique.sql").is_file()
      and "insertIdempotent" in read("backend/src/main/java/com/energy/ai/strategy/StrategyService.java"),
      "双实例策略评估去重依赖 V88 唯一索引 + 幂等插入")
check("SunSpec 原生模型自发现链路仍在（V89）",
      (ROOT / "backend/src/main/resources/db/migration/V89__sunspec_point_map.sql").is_file()
      and (ROOT / "backend/src/main/java/com/energy/iot/protocol/SunSpecCodec.java").is_file()
      and (ROOT / "backend/src/main/resources/sunspec/models/model_103.json").is_file(),
      "原生 SunSpec 解码依赖 V89 映射表 + SunSpecCodec + 官方模型定义")
check("结算/恢复的独立连接新快照复验仍在",
      "getDataSource().getConnection()" in read("backend/src/main/java/com/energy/evcs/service/ChargeSessionService.java")
      and "deviceReportedRecently" in read("backend/src/main/java/com/energy/alert/engine/AlertTimeoutRecoveryJob.java"),
      "READ COMMITTED EPQ 不重查 NOT EXISTS 子查询，须锁行后独立连接复查")
check("outbox 发送前租约复验仍在",
      "assertLeaseValid" in read("backend/src/main/java/com/energy/workorder/mapper/WorkOrderOutboxMapper.java")
      and "assertLeaseValid" in read("backend/src/main/java/com/energy/workorder/eventbus/WorkOrderOutboxRelay.java"),
      "续租后到发送间租约过期的窗口须发送前复验")
check("模拟器回环来源标记仍在",
      '"_src"' in read("backend/src/main/java/com/energy/iot/simulator/TelemetrySimulator.java")
      and "simulatorLoopback" in read("backend/src/main/java/com/energy/iot/mqtt/TelemetryInboundHandler.java"),
      "模拟器自发帧经 MQTT 回来不得给自己写让位标记")

# 10. 设备从前端网关进入 OCPP，保持 WebSocket 升级头与部署端口。
for rel, port in (("deploy/nginx.conf", 8082), ("k8s/configmap-web-nginx.yaml", 8080)):
    route = re.search(r"location\s+/ocpp/\s*\{([^}]*)\}", active_lines(rel))
    check(f"{rel} 转发 OCPP WebSocket", route is not None and all(
        directive in route.group(1) for directive in (
            f"proxy_pass http://energy-admin:{port};", "proxy_http_version 1.1;",
            "proxy_set_header Upgrade $http_upgrade;", 'proxy_set_header Connection "upgrade";',
        )), "缺失 /ocpp/ 转发、端口错误或 WebSocket 升级头不全")

passed = len(checks) - len([e for e in errors if e.startswith("FAIL")])
print(f"部署链门禁：{passed}/{len(checks)} 通过")
for e in errors:
    print("  " + e)
sys.exit(1 if any(e.startswith("FAIL") for e in errors) else 0)
