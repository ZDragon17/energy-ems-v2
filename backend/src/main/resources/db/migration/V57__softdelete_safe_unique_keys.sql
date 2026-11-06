-- V57: sys_user.username / device_instance.sn 唯一约束改软删安全部分索引
--
-- 背景：两表均有 deleted 逻辑删列（全局 logic-delete，软删行物理保留），
-- 普通列级 UNIQUE 会永久占用 username/SN——删除后同键无法重建
-- （V34 已为 one_line_diagram / report_template / emission_factor 修同样问题，独漏这两张最老的表）。
--
-- 影响范围：仅约束形态；正常数据（deleted=0）唯一性语义不变。
-- 回滚：逆向还原为普通 UNIQUE 约束（会复现"删除后无法重建"，勿回滚）。
--
-- 约束名为 V1 建表时的 PG 自动命名（列级 UNIQUE → {table}_{column}_key）。

ALTER TABLE sys_user DROP CONSTRAINT IF EXISTS sys_user_username_key;
CREATE UNIQUE INDEX IF NOT EXISTS uq_sys_user_username ON sys_user (username) WHERE deleted = 0;

ALTER TABLE device_instance DROP CONSTRAINT IF EXISTS device_instance_sn_key;
CREATE UNIQUE INDEX IF NOT EXISTS uq_device_instance_sn ON device_instance (sn) WHERE deleted = 0;
