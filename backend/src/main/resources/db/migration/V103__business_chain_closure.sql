ALTER TABLE alert_rule ADD COLUMN auto_work_order BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX idx_work_order_alert_source
    ON work_order (tenant_id, site_id, alert_record_id, id)
    WHERE alert_record_id IS NOT NULL;

CREATE UNIQUE INDEX uk_gl_automatic_source_line
    ON gl_entry (tenant_id, site_id, source_type, source_id, line_no)
    WHERE source_type IN ('ems_monthly_bill', 'ems_bill_receipt', 'ems_charge_session', 'ems_vpp_settlement');
