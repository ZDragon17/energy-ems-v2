# 性能测试

本目录包含两类压测脚本：Locust（Python）与 JMeter（XML 计划）。

## 前置条件

1. 后端 API 已在 `http://localhost:8080` 运行；
2. PostgreSQL / Redis / TimescaleDB 已就绪（可 `docker-compose up -d`）；
3. 数据库中已预置至少 100 台设备（SN: `SITE-001` ~ `SITE-100`），否则遥测上报会返回 404。

## Locust 压测（遥测上报）

```bash
pip install locust
locust -f locustfile.py --host=http://localhost:8080
```

打开 http://localhost:8089 ，设置：

| 参数 | 值 |
|------|-----|
| Number of users | 50 |
| Ramp up users | 5 / second |
| Run time | 5m |

脚本行为：每个虚拟用户启动时登录拿 token，之后每 5 秒从 100 个站点 SN 池中随机选一台上报 `soc` 遥测。

## JMeter 压测（登录 + 历史曲线查询）

用 JMeter GUI 打开 `jmeter-plan.jmx`：

```bash
jmeter -t jmeter-plan.jmx -n -l result.jtl
```

计划内容：

- **线程组**：50 并发用户，循环 10 次；
- **登录请求**：POST `/api/auth/login`，提取 token 存入变量；
- **历史曲线查询**：GET `/api/revenue/power-curve?siteId=1&days=30`，携带 token。

## 说明

- 本机无 Docker / Python / JMeter 环境，以上脚本未实际执行；在具备上述环境的机器上可直接运行。
- 压测数据会写入真实业务表，建议在隔离环境执行。
