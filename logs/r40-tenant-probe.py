# -*- coding: utf-8 -*-
"""R40 越权运行时探针：低权租户用户访问他租户资源必须 403/404，不得 200 泄数据"""
import json, urllib.request

BASE = "http://localhost:8081"

def login(username, password):
    body = json.dumps({"username": username, "password": password}).encode()
    req = urllib.request.Request(BASE + "/api/auth/login", data=body,
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=10) as r:
        d = json.loads(r.read())
    return d["data"]["token"]

def get(token, path):
    req = urllib.request.Request(BASE + path, headers={"Authorization": "Bearer " + token})
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.status, json.loads(r.read())
    except urllib.error.HTTPError as e:
        try: body = json.loads(e.read())
        except Exception: body = {}
        return e.code, body

results = []
def rec(case, code, d, expect_leak=False):
    leaked = expect_leak and code == 200 and d.get("data") not in (None, [], {})
    results.append((case, code, "LEAK" if leaked else "ok"))

# --- 管理员登录拿全量参照 ---
tk_admin = login("admin", "admin123")
code, d = get(tk_admin, "/api/sites?page=1&size=100")
sites = (d.get("data") or {}).get("records") or []
tenants = {}
for s in sites:
    tenants.setdefault(s.get("tenantId"), []).append(s["id"])
print("sites total:", len(sites), "tenant map:", {k: len(v) for k, v in tenants.items()})

# 找两个不同租户的站点
tids = sorted(tenants.keys())
if len(tids) >= 2:
    other_tenant_sites = tenants[tids[1]] if tenants.get(1) and tids[1] != 1 else tenants[tids[0]]
    my_site = tenants.get(1, [None])[0]
    other_site = next((s for t, ss in tenants.items() if t != 1 for s in ss), None)
    if my_site and other_site and my_site != other_site:
        # 管理员能看两个站点（基线）
        rec("admin sees own site", *get(tk_admin, f"/api/sites/{my_site}")[0:1], get(tk_admin, f"/api/sites/{my_site}")[1], True)
        c2, d2 = get(tk_admin, f"/api/devices?siteId={other_site}&page=1&size=10")
        rec("admin lists other-tenant devices (baseline 200)", c2, d2, True)
        print("baseline admin /sites/%d ->" % my_site, c2)
        print("baseline admin devices@other-site ->", c2)

# --- R128 式受限用户：新建一个 viewer 角色用户交叉验证 ---
# 用已有测试账号若存在
for u, p in (("test_a_admin", "Test_a@123"), ("r128user", "r128874446")):
    try:
        tk = login(u, p)
        print("login ok:", u)
        break
    except Exception:
        tk = None
if tk:
    # 受限用户尝试列举所有站点（应只见授权站点）
    c, d = get(tk, "/api/sites?page=1&size=100")
    rec("restricted lists sites", c, d, True)
    recs = (d.get("data") or {}).get("records") or []
    print("restricted %s sees %d sites" % (u, len(recs)))
    # 对每个他租户站点逐一探测
    for t, ss in tenants.items():
        for sid in ss[:3]:
            c, d = get(tk, f"/api/sites/{sid}")
            visible = c == 200 and d.get("data")
            allowed = any(sid == s["id"] for s in recs)
            if visible and not allowed:
                results.append(("HORIZONTAL site %d visible but not in list" % sid, c, "LEAK"))
            elif visible:
                results.append(("site %d in-list visible" % sid, c, "ok"))
    # 设备命令越权
    for t, ss in tenants.items():
        for sid in ss[:2]:
            c, d = get(tk, f"/api/devices?siteId={sid}&page=1&size=5")
            devs = ((d.get("data") or {}).get("records") or [])
            allowed = any(sid == s["id"] for s in recs)
            if devs and not allowed:
                results.append(("HORIZONTAL devices@site %d returned for unauthorized user" % sid, c, "LEAK"))
            elif devs:
                did = devs[0]["id"]
                body = json.dumps({"functionCode": "switch", "params": "{}"}).encode()
                req = urllib.request.Request(BASE + f"/api/devices/{did}/command", data=body,
                                             headers={"Authorization": "Bearer " + tk, "Content-Type": "application/json"})
                try:
                    with urllib.request.urlopen(req, timeout=10) as r:
                        cc = r.status
                except urllib.error.HTTPError as e:
                    cc = e.code
                results.append(("device command @unauthorized site %d -> %d" % (sid, cc), cc, "ok" if cc in (403, 404) else "LEAK"))

leaks = [r for r in results if r[2] == "LEAK"]
print("\n=== R40 RESULT ===")
for c, code, verdict in results:
    print(f"  [{verdict}] {c} -> {code}")
print("TOTAL:", len(results), "LEAKS:", len(leaks))
