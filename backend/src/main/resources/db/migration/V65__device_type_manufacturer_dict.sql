-- V65: 产品目录上游维度化——设备类型 + 厂商品牌独立维护面（平台侧）
--
-- 背景（用户报告）：接入的厂商、品牌、设备类型是物模型的上游维度，
-- 需要平台独立维护并可展示；此前 category/manufacturer 是散字符串
-- （前端 CATEGORY_META 硬编码四类 + 厂商自由文本），无法独立增改、
-- 无品牌备注/联系信息、无独立统计口径。
--
-- 设计（与 R56 三分法一致：共享目录 = 平台行 + 读共享 + 写仅超管）：
--   device_type    设备类型字典（code 唯一，pcs/inverter/meter/charger 种子
--                  与既有解码管线/看板/AI 查询的 category 硬编码值对齐——
--                  product_template.category 继续存 code 字符串，业务代码零改动）；
--   manufacturer   厂商品牌字典（name 唯一，带联系人/网址备注）；
--   product_template 加 type_id / manufacturer_id 外键（可空=兼容手工行），
--   旧数据按既有 category/manufacturer 文本自动建维度行并回填。
--
-- 影响范围：新建 2 表 + 序列；UPDATE product_template 加 2 列 + 回填；
--          不改任何业务表数据；解码/看板/AI 代码零改动（category code 不变）。
-- 回滚：ALTER TABLE product_template DROP COLUMN manufacturer_id, DROP COLUMN type_id;
--      DROP TABLE IF EXISTS manufacturer; DROP TABLE IF EXISTS device_type;

CREATE TABLE IF NOT EXISTS device_type (
    id          BIGSERIAL PRIMARY KEY,
    code        VARCHAR(32)  NOT NULL UNIQUE,
    name        VARCHAR(64)  NOT NULL,
    description VARCHAR(255),
    sort        INT          NOT NULL DEFAULT 0,
    enabled     SMALLINT     NOT NULL DEFAULT 1,
    create_time TIMESTAMP    NOT NULL DEFAULT now(),
    update_time TIMESTAMP    NOT NULL DEFAULT now()
);
COMMENT ON TABLE device_type IS '设备类型字典（平台共享目录）：product_template.category 存其 code';

CREATE TABLE IF NOT EXISTS manufacturer (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(128) NOT NULL UNIQUE,
    contact     VARCHAR(64),
    website     VARCHAR(255),
    remark      VARCHAR(255),
    enabled     SMALLINT     NOT NULL DEFAULT 1,
    create_time TIMESTAMP    NOT NULL DEFAULT now(),
    update_time TIMESTAMP    NOT NULL DEFAULT now()
);
COMMENT ON TABLE manufacturer IS '厂商/品牌字典（平台共享目录）：product_template.manufacturer_id 外键';

ALTER TABLE product_template ADD COLUMN IF NOT EXISTS type_id          BIGINT;
ALTER TABLE product_template ADD COLUMN IF NOT EXISTS manufacturer_id  BIGINT;
COMMENT ON COLUMN product_template.type_id         IS '设备类型（device_type.id；category 冗余 code 供解码管线/查询继续使用）';
COMMENT ON COLUMN product_template.manufacturer_id IS '厂商品牌（manufacturer.id；manufacturer 文本冗余供历史展示）';

-- 旧数据回填：既有 category 值建类型行（若不存在）
INSERT INTO device_type (code, name, sort)
SELECT v.code, v.name, v.sort
FROM (VALUES
    ('pcs',      '储能变流器', 10),
    ('inverter', '光伏逆变器', 20),
    ('meter',    '电表',      30),
    ('charger',  '充电桩',    40)
) AS v(code, name, sort)
WHERE NOT EXISTS (SELECT 1 FROM device_type d WHERE d.code = v.code);

-- 既有 manufacturer 文本建厂商行（若不存在）
INSERT INTO manufacturer (name)
SELECT DISTINCT pt.manufacturer
FROM product_template pt
WHERE pt.manufacturer IS NOT NULL AND pt.manufacturer <> ''
  AND NOT EXISTS (SELECT 1 FROM manufacturer m WHERE m.name = pt.manufacturer);

-- 产品行回填外键
UPDATE product_template pt
SET    type_id = d.id,
       manufacturer_id = m.id
FROM   device_type d, manufacturer m
WHERE  pt.category = d.code
  AND  pt.manufacturer = m.name
  AND  (pt.type_id IS NULL OR pt.manufacturer_id IS NULL);

SELECT setval(pg_get_serial_sequence('device_type', 'id'),   GREATEST((SELECT MAX(id) FROM device_type), 1), true);
SELECT setval(pg_get_serial_sequence('manufacturer', 'id'),  GREATEST((SELECT MAX(id) FROM manufacturer), 1), true);
