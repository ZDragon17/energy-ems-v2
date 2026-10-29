"""
Locust 压测脚本：模拟多站点设备遥测上报。

运行方式（在 performance/ 目录下）：
    pip install locust
    locust -f locustfile.py --host=http://localhost:8080

Web UI 打开 http://localhost:8089 ，设置：
    Number of users: 50
    Ramp up: 5
    Run time: 5m

前置条件：
    1. 后端 API 已在 http://localhost:8080 运行；
    2. 数据库中已预置 100 台设备（SN: SITE-001 ~ SITE-100），否则上报会返回 404。
"""

import random
import time

from locust import HttpUser, task, between


class TelemetryUser(HttpUser):
    """模拟一台上报遥测的设备客户端。"""

    # 每个任务之间等待 5 秒（每用户每 5 秒上报一帧）
    wait_time = between(5, 5)

    # 100 个站点/设备 SN 池
    SITE_SNS = [f"SITE-{i:03d}" for i in range(1, 101)]

    def on_start(self):
        """启动时登录拿 token，后续请求携带 Authorization。"""
        resp = self.client.post(
            "/api/auth/login",
            json={"username": "admin", "password": "admin123"},
            name="/api/auth/login",
        )
        data = resp.json().get("data", {})
        self.token = data.get("token", "")

    @task
    def report_telemetry(self):
        """上报一帧 SOC 遥测，SN 从 100 个站点中随机选。"""
        sn = random.choice(self.SITE_SNS)
        soc = round(random.uniform(0, 100), 2)
        headers = {"Authorization": self.token} if self.token else {}
        self.client.post(
            "/api/devices/telemetry",
            json={"sn": sn, "metric": "soc", "value": soc},
            headers=headers,
            name="/api/devices/telemetry",
        )
