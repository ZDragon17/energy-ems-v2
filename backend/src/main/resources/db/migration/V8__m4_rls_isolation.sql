-- =====================================================================
-- M4.1 PostgreSQL RLS 站点隔离（纵深防御层）
-- 应用层 TenantContext 已有站点过滤；本层防「应用漏过滤」的兜底：
-- 会话设 app.current_site_id 后，跨站点行自动不可见。
-- 超管（未设变量的会话）不受限，与 TenantContext null=全可见口径一致。
-- =====================================================================

-- telemetry 补 site_id（从 device_instance 反填，冗余列换 RLS 可判定）
ALTER TABLE device_telemetry ADD COLUMN IF NOT EXISTS site_id BIGINT;
UPDATE device_telemetry t
SET site_id = d.site_id
FROM device_instance d
WHERE t.device_sn = d.sn AND t.site_id IS NULL;
CREATE INDEX IF NOT EXISTS idx_telemetry_site ON device_telemetry(site_id);

-- RLS 启用 + 策略：会话变量命中或未设（超管）才可见
ALTER TABLE device_telemetry ENABLE ROW LEVEL SECURITY;
ALTER TABLE device_telemetry FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS site_isolation ON device_telemetry;
CREATE POLICY site_isolation ON device_telemetry
    USING (site_id::text = current_setting('app.current_site_id', true) OR current_setting('app.current_site_id', true) IS NULL);

-- 写入路径统一触发器兜底 site_id（应用层不传也能对齐 SN 所属站点）
CREATE OR REPLACE FUNCTION fill_telemetry_site() RETURNS trigger AS $fill$
DECLARE
    owner_site BIGINT;
BEGIN
    IF NEW.site_id IS NULL THEN
        SELECT site_id INTO owner_site FROM device_instance WHERE sn = NEW.device_sn;
        NEW.site_id := owner_site;
    END IF;
    RETURN NEW;
END
$fill$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_fill_telemetry_site ON device_telemetry;
CREATE TRIGGER trg_fill_telemetry_site
    BEFORE INSERT ON device_telemetry
    FOR EACH ROW EXECUTE FUNCTION fill_telemetry_site();
