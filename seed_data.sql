-- 插入示例站点
INSERT INTO site (tenant_id, name, type, address, capacity_kw, transformer_kva, status, deleted) 
VALUES 
(1, '深圳南山工厂', 'factory', '深圳市南山区科技园南区', 5000, 8000, 1, 0),
(1, '宝安光储充示范站', 'evcs', '深圳市宝安区沙井街道', 1000, 2000, 1, 0);

-- 插入设备实例
INSERT INTO device_instance (tenant_id, site_id, product_id, sn, name, protocol, status, deleted) 
VALUES 
(1, 1, 1, 'PCS-SZ-001', '1#储能PCS', 'modbus', 1, 0),
(1, 1, 3, 'METER-SZ-001', '1#进线电表', 'modbus', 1, 0);
