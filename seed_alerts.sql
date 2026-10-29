-- 告警记录种子数据
INSERT INTO alert_record (tenant_id, site_id, device_id, level, metric, value, message, status, occur_time) 
VALUES 
(1, 1, 1, 'urgent', 'temperature', 58.5, '储能PCS电芯温度超过55℃阈值', 'active', NOW() - INTERVAL '2 hours'),
(1, 1, 2, 'important', 'offline_duration', 12.0, '进线电表离线超过10分钟', 'active', NOW() - INTERVAL '30 minutes'),
(1, 1, NULL, 'info', 'tou_period', NULL, '峰段开始，建议储能放电', 'recovered', NOW() - INTERVAL '4 hours')
ON CONFLICT DO NOTHING;
