# -*- coding: utf-8 -*-
"""R55 验收 v2：S1 按 tenantName 判；S3 建临时租户3用户走 /api/org/roles 实测后清理"""
import json, urllib.request as u

BASE = 'http://localhost:8081'
def api(tk, method, path, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = u.Request(BASE+path, data=data, method=method,
        headers={'Authorization':'Bearer '+tk,'Content-Type':'application/json'} if tk else {'Content-Type':'application/json'})
    try:
        with u.urlopen(req, timeout=15) as r: return r.status, json.loads(r.read())
    except u.HTTPError as e:
        try: return e.code, json.loads(e.read())
        except Exception: return e.code, {}

body = json.dumps({'username':'admin','password':'admin123'}).encode()
req = u.Request(BASE+'/api/auth/login', data=body, headers={'Content-Type':'application/json'})
tk = json.loads(u.urlopen(req, timeout=10).read())['data']['token']
ok = True

# S1 平台角色页默认：只剩 tenantName=平台 的全局角色
c, d = api(tk, 'GET', '/api/system/roles?pageNum=1&pageSize=100')
recs = (d.get('data') or {}).get('records') or []
leak = [r for r in recs if r.get('tenantName') != '平台']
print('S1 平台页默认: rows=%d %s, 非平台行=%d (必须0)' % (len(recs), [r.get('name') for r in recs], len(leak)))
ok &= len(leak) == 0

# S2 includeTenantRoles=true：含 ceshi111 + 锚点
c, d = api(tk, 'GET', '/api/system/roles?pageNum=1&pageSize=100&includeTenantRoles=true')
recs2 = (d.get('data') or {}).get('records') or []
has_ceshi = any(r.get('name') == 'ceshi111' for r in recs2)
anchors = sum(1 for r in recs2 if r.get('code') == 'admin' and r.get('tenantId'))
print('S2 include=true: rows=%d, 含ceshi111=%s, 锚点=%d' % (len(recs2), has_ceshi, anchors))
ok &= has_ceshi and anchors > 0

# S3 建临时用户（tenant3，挂 9704 锚点）→ /api/org/roles 只见本租户
r9704 = next((r for r in recs2 if r.get('id') == 9704), None)
t3 = next((r for r in recs2 if r.get('code') == 'admin' and r.get('tenantName') == '调通测试A'), None)
rid = t3['id'] if t3 else (r9704['id'] if r9704 else None)
uname = 'r55probe' + str(hash(str(anchors)) % 10000)
c, d = api(tk, 'POST', '/api/system/users', {'username': uname, 'password': 'R55probe@2026', 'nickname': 'R55探针', 'roleIds': [rid], 'tenantId': 3})
print('S3.1 建用户(tenant3, role=%s):' % rid, c, d.get('code'))
c, d = api(tk, 'GET', f'/api/system/users?pageNum=1&pageSize=20&username={uname}')
recs_u = (d.get('data') or {}).get('records') or []
uid = recs_u[0]['id'] if recs_u else None
print('S3.2 uid:', uid, '| tenant:', recs_u[0].get('tenantName') if recs_u else None)
c, d = api(None, 'POST', '/api/auth/login', {'username': uname, 'password': 'R55probe@2026'})
tk3 = d.get('data', {}).get('token') if c == 200 else None
if tk3:
    c, d = api(tk3, 'GET', '/api/org/roles?pageNum=1&pageSize=50')
    recs3 = (d.get('data') or {}).get('records') or []
    names3 = [(r.get('name'), r.get('tenantName')) for r in recs3]
    print('S3.3 租户视角角色:', names3)
    ok &= bool(recs3) and all(t == '调通测试A' for _, t in names3)
else:
    print('S3.3 登录失败:', c, d.get('message'))
    ok = False
# 清理
if uid:
    c, d = api(tk, 'DELETE', f'/api/system/users/{uid}')
    print('S3.4 清理临时用户:', c, d.get('code'))

print('===', 'PASS' if ok else 'FAIL', '===')
exit(0 if ok else 1)
