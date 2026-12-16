-- Match the active-device uniqueness rule so a reused SN cannot resolve to a retired site.
CREATE OR REPLACE FUNCTION fill_telemetry_site() RETURNS trigger AS $fill$
BEGIN
    IF NEW.site_id IS NULL THEN
        SELECT site_id INTO NEW.site_id
        FROM device_instance
        WHERE sn = NEW.device_sn AND deleted = 0;
    END IF;
    RETURN NEW;
END
$fill$ LANGUAGE plpgsql;
