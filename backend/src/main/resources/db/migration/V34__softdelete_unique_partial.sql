-- V34: 软删行的唯一约束改部分索引（排除 deleted=1）
-- 背景：全局 logic-delete 下软删行物理保留，普通唯一约束会阻止「删除后同键重建」。
--      与 V29（computed_point）同因同修；覆盖本期新增的三张含 deleted 列 + 唯一键的表。
-- 影响范围：仅约束形态；正常数据（deleted=0）唯一性语义不变。
-- 回滚：按各索引逆操作还原为普通 UNIQUE 约束（会复现"删除后无法重建"，勿回滚）。

ALTER TABLE one_line_diagram DROP CONSTRAINT IF EXISTS one_line_diagram_site_id_name_key;
CREATE UNIQUE INDEX IF NOT EXISTS uq_one_line_site_name ON one_line_diagram (site_id, name) WHERE deleted = 0;

ALTER TABLE report_template DROP CONSTRAINT IF EXISTS report_template_site_id_name_key;
CREATE UNIQUE INDEX IF NOT EXISTS uq_report_site_name ON report_template (site_id, name) WHERE deleted = 0;

ALTER TABLE emission_factor DROP CONSTRAINT IF EXISTS emission_factor_tenant_id_region_year_media_key;
CREATE UNIQUE INDEX IF NOT EXISTS uq_emission_factor_key
    ON emission_factor (tenant_id, region, year, media) WHERE deleted = 0;
