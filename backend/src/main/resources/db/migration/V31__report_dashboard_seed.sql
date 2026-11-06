-- V31: 报表中心/大屏设计器菜单 + 默认看板种子
-- 影响范围：新增 2 行 sys_menu + 绑定 + 1 行 dashboard_config，不改既有行。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id IN (71, 72);
--      DELETE FROM sys_menu WHERE id IN (71, 72);
--      DELETE FROM dashboard_config WHERE name = '默认大屏';

INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    (71, 2, '报表中心',     'C', '/reports', 6),
    (72, 5, '大屏设计器',   'C', '/admin/dashboard-designer', 12)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m WHERE m.id IN (71, 72)
ON CONFLICT DO NOTHING;

-- 默认看板：复刻现行 BigScreen 三列布局（发布态，设计器上线即有可编辑底稿）。
-- 画布 1920×1080；头部 ~72px，卡片 y ≥ 96。
INSERT INTO dashboard_config (id, tenant_id, name, draft_json, published_json, publish_time) VALUES
    (1, 1, '默认大屏',
     '{"cards":['
     || '{"id":"c1","type":"power-curve","title":"实时功率","x":24,"y":96,"w":600,"h":430},'
     || '{"id":"c2","type":"composition","title":"峰平谷电量构成","x":24,"y":550,"w":600,"h":460},'
     || '{"id":"c3","type":"soc","title":"储能 SOC","x":648,"y":96,"w":600,"h":270},'
     || '{"id":"c4","type":"load","title":"变压器负荷","x":648,"y":390,"w":600,"h":270},'
     || '{"id":"c5","type":"kpi","title":"今日收益","x":648,"y":684,"w":600,"h":326},'
     || '{"id":"c6","type":"alerts","title":"实时告警","x":1272,"y":96,"w":624,"h":430},'
     || '{"id":"c7","type":"ranking","title":"站点收益排行","x":1272,"y":550,"w":624,"h":460}'
     || ']}',
     '{"cards":['
     || '{"id":"c1","type":"power-curve","title":"实时功率","x":24,"y":96,"w":600,"h":430},'
     || '{"id":"c2","type":"composition","title":"峰平谷电量构成","x":24,"y":550,"w":600,"h":460},'
     || '{"id":"c3","type":"soc","title":"储能 SOC","x":648,"y":96,"w":600,"h":270},'
     || '{"id":"c4","type":"load","title":"变压器负荷","x":648,"y":390,"w":600,"h":270},'
     || '{"id":"c5","type":"kpi","title":"今日收益","x":648,"y":684,"w":600,"h":326},'
     || '{"id":"c6","type":"alerts","title":"实时告警","x":1272,"y":96,"w":624,"h":430},'
     || '{"id":"c7","type":"ranking","title":"站点收益排行","x":1272,"y":550,"w":624,"h":460}'
     || ']}',
     now())
ON CONFLICT (id) DO NOTHING;

-- 序列推到 2000：手工/程序新插看板不与种子 ID 冲突
SELECT setval(pg_get_serial_sequence('dashboard_config', 'id'), 1000, false);
