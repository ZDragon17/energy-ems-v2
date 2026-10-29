-- =============================================================
-- 种子数据：超管 / 白标 / 产品模板 / 深圳工业分时电价
-- =============================================================

-- 超管账号 admin / admin123（BCrypt，首次登录后请修改）
INSERT INTO sys_user (id, username, password, nickname, status)
VALUES (1, 'admin', '$2b$10$VSELFqwAl8TfXuJLfmhnmewqQiBVth0zAlaZjtOWznYoiTb0RJv3a', '超级管理员', 1);

INSERT INTO sys_role (id, code, name, remark) VALUES (1, 'SUPER_ADMIN', '超级管理员', '全部权限');
INSERT INTO sys_user_role (user_id, role_id) VALUES (1, 1);

INSERT INTO sys_white_label (id, system_name, logo_url)
VALUES (1, '工商业能源管理系统', '/logo.png');

-- ---------- 预置产品物模型 ----------
-- 储能 PCS
INSERT INTO product_template (id, category, name, manufacturer, model, thing_model_json)
VALUES (1, 'pcs', '储能变流器 PCS', 'Sungrow', 'PCS-125K',
'{
  "properties": [
    {"code":"soc","name":"电池SOC","unit":"%","type":"number"},
    {"code":"activePower","name":"有功功率","unit":"kW","type":"number"},
    {"code":"temperature","name":"电芯温度","unit":"℃","type":"number"},
    {"code":"status","name":"运行状态","unit":"","type":"string"}
  ],
  "functions": [
    {"code":"charge","name":"远程充电","params":[{"code":"power","type":"number"}]},
    {"code":"discharge","name":"远程放电","params":[{"code":"power","type":"number"}]},
    {"code":"stop","name":"停机","params":[]}
  ],
  "events": [
    {"code":"highTemp","name":"高温告警","level":"urgent"}
  ]
}');

-- 光伏逆变器
INSERT INTO product_template (id, category, name, manufacturer, model, thing_model_json)
VALUES (2, 'inverter', '光伏逆变器', 'Huawei', 'SUN2000-100K',
'{
  "properties": [
    {"code":"activePower","name":"有功功率","unit":"kW","type":"number"},
    {"code":"dailyYield","name":"日发电量","unit":"kWh","type":"number"},
    {"code":"temperature","name":"机内温度","unit":"℃","type":"number"}
  ],
  "functions": [{"code":"stop","name":"停机","params":[]}],
  "events": [{"code":"fault","name":"故障","level":"urgent"}]
}');

-- 电表
INSERT INTO product_template (id, category, name, manufacturer, model, thing_model_json)
VALUES (3, 'meter', '智能电表', 'Chint', 'DTSU666',
'{
  "properties": [
    {"code":"activePower","name":"有功功率","unit":"kW","type":"number"},
    {"code":"importKwh","name":"正向有功电能","unit":"kWh","type":"number"},
    {"code":"voltage","name":"电压","unit":"V","type":"number"},
    {"code":"current","name":"电流","unit":"A","type":"number"}
  ],
  "functions": [],
  "events": []
}');

-- 充电桩
INSERT INTO product_template (id, category, name, manufacturer, model, thing_model_json)
VALUES (4, 'charger', '直流充电桩', 'StarCharge', 'DC-120K',
'{
  "properties": [
    {"code":"power","name":"输出功率","unit":"kW","type":"number"},
    {"code":"sessionKwh","name":"本次充电量","unit":"kWh","type":"number"},
    {"code":"gunStatus","name":"枪状态","unit":"","type":"string"}
  ],
  "functions": [
    {"code":"startCharge","name":"启动充电","params":[{"code":"gun","type":"number"}]},
    {"code":"stopCharge","name":"停止充电","params":[{"code":"gun","type":"number"}]}
  ],
  "events": [{"code":"gunError","name":"充电桩故障","level":"important"}]
}');

-- ---------- 深圳工业分时电价（1-10kV 一般工商业，示例价，可改） ----------
INSERT INTO tariff_scheme (id, site_id, name, mode, effective_date)
VALUES (1, 0, '深圳工业分时电价(默认)', 'tou', '2026-01-01');

-- 尖峰/峰段 09:00-12:00、14:00-19:00
INSERT INTO tariff_tou_period (scheme_id, period_type, start_time, end_time, price) VALUES
(1, 'peak',  '09:00', '12:00', 1.0500),
(1, 'peak',  '14:00', '19:00', 1.0500),
-- 平段 08:00-09:00、12:00-14:00、19:00-24:00
(1, 'flat',  '08:00', '09:00', 0.6500),
(1, 'flat',  '12:00', '14:00', 0.6500),
(1, 'flat',  '19:00', '24:00', 0.6500),
-- 谷段 00:00-08:00
(1, 'valley', '00:00', '08:00', 0.3000);

-- 需量电价
INSERT INTO tariff_demand (scheme_id, price_per_kw, demand_type) VALUES (1, 38.0000, 'max');
