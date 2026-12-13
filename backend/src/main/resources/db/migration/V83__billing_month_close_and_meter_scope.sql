ALTER TABLE bill_daily ADD COLUMN meter_scope TEXT;
ALTER TABLE bill_monthly ADD COLUMN meter_scope TEXT;
ALTER TABLE bill_monthly ADD COLUMN billing_period_id BIGINT REFERENCES billing_period(id);
