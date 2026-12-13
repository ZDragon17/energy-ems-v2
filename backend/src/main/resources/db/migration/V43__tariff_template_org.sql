-- V43: 电价模板化 + 组织管理数据地基
-- 1) tariff_scheme：site_id 放宽可空（平台模板不绑站点）+ is_template 标志——
--    平台维护权威电价模板（is_template=1, site_id=NULL, tenant_id=1），客户一键引用
--    （复制为 is_template=0, site_id=自己站点的方案）或自建。
-- 2) sys_role.tenant_id 列 V1 已存在（默认 1），无需 DDL——租户隔离在服务层按会话分流
--    （非超管只见/只动本租户角色，SUPER_ADMIN 全局角色由平台侧维护，保留角色码不可占用）。
--
-- 影响范围：ALTER tariff_scheme 2 处。
-- 回滚：ALTER TABLE tariff_scheme DROP COLUMN IF EXISTS is_template;
--      ALTER TABLE tariff_scheme ALTER COLUMN site_id SET NOT NULL;（需先清理模板行）

ALTER TABLE tariff_scheme ALTER COLUMN site_id DROP NOT NULL;
ALTER TABLE tariff_scheme ADD COLUMN IF NOT EXISTS is_template SMALLINT NOT NULL DEFAULT 0;
COMMENT ON COLUMN tariff_scheme.is_template IS '1=平台电价模板（site_id 为空，仅平台侧维护）；0=站点方案（客户引用/自建）';
