-- 插入超级管理员角色
INSERT INTO sys_role (id, tenant_id, code, name, remark, deleted, create_time, update_time)
VALUES (1, 1, 'admin', '超级管理员', '系统最高权限', 0, NOW(), NOW())
ON CONFLICT (id) DO NOTHING;

-- 关联admin用户到admin角色
INSERT INTO sys_user_role (id, user_id, role_id)
VALUES (1, 1, 1)
ON CONFLICT DO NOTHING;
