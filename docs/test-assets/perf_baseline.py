# -*- coding: utf-8 -*-
"""R21: 端点响应时间基线矩阵（首建性能资产，每轮走查可复跑对比）。"""
import json
import time
import urllib.request

BASE = 'http://localhost:8081'
pw = ''
with open(r'D:\orcaworkspaces\energy-ems-v2\.env', encoding='utf-8') as f:
    for line in f:
        if line.startswith('E2E_ADMIN_PASSWORD='):
            pw = line.strip().split('=', 1)[1]

req = urllib.request.Request(BASE + '/api/auth/login', method='POST',
                             data=json.dumps({'username': 'admin', 'password': pw}).encode(),
                             headers={'Content-Type': 'application/json'})
with urllib.request.urlopen(req) as r:
    token = json.load(r)['data']['token']
HDR = {'Authorization': 'Bearer ' + token}

ENDPOINTS = [
    ('登录后首页数据 /api/dashboard/energy-ranking', '/api/dashboard/energy-ranking?days=7'),
    ('告警列表 p1', '/api/alert/records?page=1&size=20'),
    ('告警列表 p3（深页）', '/api/alert/records?page=3&size=20'),
    ('月账单', '/api/billing/monthly?page=1&size=20'),
    ('收益构成', '/api/billing/composition?siteId=205'),
    ('收益总览', '/api/revenue/overview?siteId=205'),
    ('收益日报', '/api/revenue/daily?siteId=205&page=1&size=20'),
    ('站点列表', '/api/sites?pageNum=1&pageSize=50'),
    ('设备列表', '/api/devices'),
    ('设备详情', '/api/devices/9601'),
    ('设备实时状态', '/api/devices/9601/state'),
    ('费率方案', '/api/tariff/sites/205/schemes'),
    ('工单列表', '/api/work-orders'),
    ('用户列表', '/api/system/users?pageNum=1&pageSize=50'),
    ('操作日志 p1', '/api/operation-logs?page=1&size=20'),
    ('菜单树', '/api/system/users/me/menus'),
    ('平台概览', '/api/platform/overview'),
    ('碳排月报', '/api/carbon/monthly?siteId=205&start=2026-10-01&end=2026-11-01'),
    ('需量摘要', '/api/demand/summary?siteId=205&start=2026-10-01&end=2026-11-01'),
    ('策略评估历史', '/api/devices/9601/strategy/evaluations'),
]

rows = []
for name, url in ENDPOINTS:
    times = []
    for _ in range(3):
        t0 = time.perf_counter()
        r2 = urllib.request.Request(BASE + url, headers=HDR)
        with urllib.request.urlopen(r2, timeout=30) as resp:
            json.load(resp)
        times.append((time.perf_counter() - t0) * 1000)
    rows.append((name, min(times), sum(times) / len(times), max(times)))

rows.sort(key=lambda r: -r[2])
print('%-42s %8s %8s %8s' % ('endpoint', 'min(ms)', 'avg(ms)', 'max(ms)'))
for name, mn, avg, mx in rows:
    mark = ' <<<' if mx > 1000 else (' <' if mx > 300 else '')
    print('%-42s %8.1f %8.1f %8.1f%s' % (name, mn, avg, mx, mark))
