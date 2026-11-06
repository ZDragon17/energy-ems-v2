-- =============================================================
-- 首登强制改密：sys_user.password_changed
-- false = 尚未改密（首次登录/管理员重置密码后强制引导修改）
-- true  = 已改密
-- 走查 P1-3：种子超管 admin 为公开默认口令，必须首登强制修改。
-- =============================================================
ALTER TABLE sys_user ADD COLUMN IF NOT EXISTS password_changed BOOLEAN NOT NULL DEFAULT FALSE;

-- 存量账号视为已完成改密，避免升级后全员被强制改密；
-- 仅种子超管 admin 保留 FALSE（默认弱口令属公开后门，首登必须改）。
UPDATE sys_user SET password_changed = TRUE WHERE username <> 'admin';
