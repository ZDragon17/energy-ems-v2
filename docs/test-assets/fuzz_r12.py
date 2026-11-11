# -*- coding: utf-8 -*-
"""R12: API fuzzing — 分页边界/排序注入/类型混淆/Unicode/负数/超长 自动化扫描."""
import json
import urllib.request
import urllib.parse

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
HDR = {'Authorization': 'Bearer ' + token, 'Content-Type': 'application/json'}

results = []


def probe(name, url, expect_codes=(0, 400, 401, 403, 404, 405, 409, 422)):
    """请求并检查返回码在可接受集内（500=疑似缺陷）。"""
    try:
        r2 = urllib.request.Request(BASE + url, headers=HDR)
        with urllib.request.urlopen(r2, timeout=15) as resp:
            body = json.load(resp)
            code = body.get('code')
            ok = code in expect_codes
            results.append((ok, name, code, '' if ok else str(body.get('message'))[:60]))
    except urllib.error.HTTPError as e:
        results.append((False, name, 'HTTP%d' % e.code, str(e)[:60]))
    except Exception as e:
        results.append((False, name, 'EXC', str(e)[:80]))


# 1) 分页边界
for name, url in [
    ('pageNum=0', '/api/sites?pageNum=0&pageSize=10'),
    ('pageNum=-1', '/api/sites?pageNum=-1&pageSize=10'),
    ('pageSize=0', '/api/sites?pageNum=1&pageSize=0'),
    ('pageSize=99999', '/api/sites?pageNum=1&pageSize=99999'),
    ('pageSize=-5', '/api/sites?pageNum=1&pageSize=-5'),
    ('pageNum=abc', '/api/sites?pageNum=abc&pageSize=10'),
    ('pageNum=99999999999999999999', '/api/sites?pageNum=99999999999999999999&pageSize=10'),
]:
    probe('分页 ' + name, url)

# 2) 排序/搜索字段注入
for name, url in [
    ("name=SQLi", "/api/sites?pageNum=1&pageSize=10&name=" + urllib.parse.quote("' OR '1'='1")),
    ("name=UNION", "/api/sites?pageNum=1&pageSize=10&name=" + urllib.parse.quote("x' UNION SELECT 1,2,3--")),
    ("name=注释截断", "/api/sites?pageNum=1&pageSize=10&name=" + urllib.parse.quote("x';--")),
    ("name=超长1KB", "/api/sites?pageNum=1&pageSize=10&name=" + urllib.parse.quote('A' * 1024)),
    ("type=枚举外", "/api/sites?pageNum=1&pageSize=10&type=" + urllib.parse.quote("'; DROP TABLE site;--")),
]:
    probe('注入 ' + name, url)

# 3) 路径参数类型混淆
for name, url in [
    ('deviceId=非数字', '/api/devices/abc/state'),
    ('deviceId=负数', '/api/devices/-1/state'),
    ('deviceId=超长', '/api/devices/' + '9' * 100 + '/state'),
    ('alertId=0', '/api/alert/records/0/ack'),
]:
    probe('路径 ' + name, url)

# 4) 遥测上报 fuzzing（毒帧闸门）
fuzz_bodies = [
    ('metric=SQL', json.dumps({'sn': 'SN-PV-001', 'metric': "x'; DROP TABLE device_telemetry;--", 'value': 1})),
    ('metric=超长', json.dumps({'sn': 'SN-PV-001', 'metric': 'A' * 200, 'value': 1})),
    ('value=超大', json.dumps({'sn': 'SN-PV-001', 'metric': 'activePower', 'value': 10 ** 30})),
    ('value=负数', json.dumps({'sn': 'SN-PV-001', 'metric': 'activePower', 'value': -999999999999999})),
    ('value=字符串', json.dumps({'sn': 'SN-PV-001', 'metric': 'activePower', 'value': 'abc'})),
    ('value=NaN形', json.dumps({'sn': 'SN-PV-001', 'metric': 'activePower', 'value': 'NaN'})),
    ('sn=空', json.dumps({'sn': '', 'metric': 'activePower', 'value': 1})),
    ('sn=注入', json.dumps({'sn': "x' OR '1'='1", 'metric': 'activePower', 'value': 1})),
]
import os  # noqa

KEY = os.environ.get('FUZZ_KEY', '')
for name, body in fuzz_bodies:
    try:
        r2 = urllib.request.Request(BASE + '/api/devices/telemetry', method='POST',
                                    data=body.encode(), headers={**HDR, 'Authorization': 'Bearer ' + KEY})
        with urllib.request.urlopen(r2, timeout=15) as resp:
            body_r = json.load(resp)
            code = body_r.get('code')
            ok = code in (0, 400, 401, 404)
            results.append((ok, '遥测 ' + name, code, '' if ok else str(body_r.get('message'))[:60]))
    except urllib.error.HTTPError as e:
        results.append((False, '遥测 ' + name, 'HTTP%d' % e.code, ''))

fails = [r for r in results if not r[0]]
print('probes=%d fail=%d' % (len(results), len(fails)))
for _, name, code, msg in fails:
    print('  FAIL %s -> %s %s' % (name, code, msg))
