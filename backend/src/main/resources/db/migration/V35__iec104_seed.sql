-- V35: IEC 60870-5-104 接入网关演示设备
-- 逆变器品类（product_id=2，V4 物模型）协议 iec104，经 MQTT 承载 APDU 帧
-- 与 Iec104Codec（M_ME_NC 短浮点遥测）及模拟器 publishIec104 编码约定配对
--
-- id 段说明（2026-11-04 调整）：原用 212-214，与库中已有设备（走查/向导临时 PCS）主键
-- 冲突导致迁移失败回滚。改到空闲高段 9500+，并让冲突子句覆盖任意唯一约束
-- （原 ON CONFLICT (sn) 只处理 sn 冲突，覆盖不到主键冲突）。
INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, last_heartbeat)
VALUES
(9500, 1, 200, 2, 'DEMO-INV-101', '101号逆变器(104)', 'iec104', 'online', LOCALTIMESTAMP - INTERVAL '1 minute'),
(9501, 1, 201, 2, 'DEMO-INV-201', '201号逆变器(104)', 'iec104', 'online', LOCALTIMESTAMP - INTERVAL '1 minute'),
(9502, 1, 202, 2, 'DEMO-INV-301', '301号逆变器(104)', 'iec104', 'online', LOCALTIMESTAMP - INTERVAL '1 minute')
ON CONFLICT DO NOTHING;

-- 序列推到 9600：后续自增插入不与种子高段冲突（V21 同类处置）
SELECT setval(pg_get_serial_sequence('device_instance', 'id'),
              GREATEST(9600, (SELECT max(id) FROM device_instance)), true);
