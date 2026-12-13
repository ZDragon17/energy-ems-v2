# RTO/RPO 与恢复回退演练

> 目标：验证目标环境真的能恢复，而不是只验证备份文件存在。

## 1. 必测指标

| 指标 | 定义 | 记录方式 |
|---|---|---|
| RTO | 从宣布故障/开始恢复到应用健康可用的时间 | 演练开始时间、数据库可用时间、应用健康时间 |
| RPO | 可接受的最大数据丢失窗口 | 基线备份时间、最后一个 WAL/归档点、恢复后最新业务时间 |
| 恢复耗时 | `pg_restore` + 校验 + 应用启动 | 工具日志和证据目录 |
| 数据一致性 | Flyway、账单、收款、OCPP 事务、遥测关键样本 | `restore-check.sql` 输出 |
| 回退耗时 | 从新版本回退到上一个应用版本并恢复健康 | 发布流水线日志 |

## 2. 演练场景

### A. 异地副本完整恢复

1. 从异地副本拉回当天 `pg_dump -Fc` 归档和 SHA-256 清单。
2. 校验哈希。
3. 新建隔离 PostgreSQL 集群。
4. `pg_restore` 到全新集群，禁止对生产库 in-place `--clean`。
5. 执行 `deploy/restore-check.sql`。
6. 启动同版本应用指向隔离库，检查健康、登录、账单、收款、OCPP 事务读回。
7. 记录 RTO/RPO。

### B. 升级演练

1. 用预发库从当前生产版本迁移到 V94。
2. 记录迁移耗时和锁表影响。
3. 执行 Flyway 校验、业务断言和应用健康检查。
4. 备份 V94 后归档。

### C. 应用回退演练

1. 停止新写入或进入维护页。
2. 回退到上一个已验证应用镜像/JAR。
3. 根据迁移策略确认旧版本兼容性；不兼容迁移必须采用“停写 + 恢复数据库 + 回退应用”方案。
4. 校验健康检查、登录、计费读路径。
5. 记录回退耗时和数据补录方案。

### D. 容量与故障演练

1. 用合同峰值或 1.5 倍预期流量压测。
2. 观察 MQTT 重连、Kafka 滞后、遥测丢弃、PG 连接/锁等待、SSE、Redis。
3. 演练数据库/Redis/Kafka/应用单节点故障。
4. 如果承诺高可用，验证双实例形态和故障接管。

## 3. 证据目录与自动化校验

```bash
python3 scripts/enterprise-acceptance.py drill-init drill-evidence/2026-06-drill
# 演练完成后填写 manifest.json
python3 scripts/enterprise-acceptance.py drill-check drill-evidence/2026-06-drill
```

`drill-check` 会在证据目录写入 `drill-check.json`；缺失字段、缺失文件或未签字都会失败。

```
drill-evidence/
  2026-XX-XX/
    inputs/
      source-dump.sha256
      offsite-manifest.json
    restore/
      pg_restore.log
      flyway.txt
      restore-check.txt
    application/
      health.json
      login.txt
      business-read.txt
    metrics/
      rto.txt
      rpo.txt
      rollback.txt
    signoff/
      acceptance.md
```

## 4. 通过标准

- [ ] 异地副本哈希校验通过。
- [ ] 隔离集群完整恢复成功。
- [ ] Flyway 版本与业务断言通过。
- [ ] 应用健康、登录、关键读路径可用。
- [ ] RTO/RPO 实测值满足合同或内部目标。
- [ ] V94 升级演练通过。
- [ ] 回退演练通过。
- [ ] 压测和故障演练结论满足容量基线。
- [ ] 演练证据归档并由负责人确认。

## 5. 停止条件

- 备份哈希不符。
- `pg_restore` 后 Flyway 或业务断言失败。
- 应用读回关键账单失败。
- 回退后无法保证数据一致性。
- RTO/RPO 超标且没有已批准的补偿方案。
