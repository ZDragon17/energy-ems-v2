-- =============================================================
-- V73：生产基线守卫（复核 R01/P0）
--
-- 背景：V2 种子携带公开默认凭据超管（admin/admin123），V4 携带演示站点/
-- 设备/遥测/账单/告警/VPP/演示用户。prod profile 会加载全部迁移——全新生产库
-- 因此自带演示经营数据与默认登录入口，仅配置数据库密码不足以消除风险。
--
-- 方案：Flyway 占位符 prodBaseline 区分环境——
--   application-prod.yml 置 true：本迁移禁用默认凭据超管 + 清除 V4 演示业务数据；
--   其余环境（application.yml 默认 false）：什么都不做，演示环境照常使用。
--
-- 兼容性（复核计划红线）：
--   * 不修改已执行的历史迁移，checksum 基于占位符替换前的原始文件，
--     dev 与 prod 对本迁移记录一致 checksum，存量库升级照常通过校验；
--   * 只清 V4 明确写入的固定 id 段（site 200/201/202、DEMO-% SN、demo 用户名），
--     不做范围批删——客户后来在自增序列上新建的真实数据（id > 211）不受影响；
--   * 真实客户数据保留，演示数据按业务外键序删除。
--
-- 初始化管理员的受控产生方式：见 deploy/sql/bootstrap-admin.sql.example
-- （生产首次部署时由运维按授权流程生成 BCrypt 口令后手工执行）。
-- =============================================================

DO $$
BEGIN
    IF '${prodBaseline}' <> 'true' THEN
        RAISE NOTICE 'V73 prod baseline guard: skipped (prodBaseline=%)', '${prodBaseline}';
        RETURN;
    END IF;
    RAISE NOTICE 'V73 prod baseline guard: disabling default admin and removing V4 demo data';

    -- 1. 默认凭据超管立即停用（status=0 拒绝登录；行保留以维持 sys_user_role 外键与审计）。
    --    生产首管由受控流程产生（见 deploy/sql/bootstrap-admin.sql.example）。
    UPDATE sys_user SET status = 0 WHERE id = 1 AND username = 'admin';

    -- 2. V4 演示业务数据按外键依赖序删除（精确锚定 V4 固定段，不批删范围）
    DELETE FROM alert_record   WHERE site_id IN (200, 201, 202);
    DELETE FROM alert_rule     WHERE site_id IN (200, 201, 202);
    DELETE FROM vpp_settlement WHERE signing_id IN (SELECT id FROM vpp_signing WHERE site_id IN (200, 201, 202));
    DELETE FROM vpp_dispatch   WHERE signing_id IN (SELECT id FROM vpp_signing WHERE site_id IN (200, 201, 202));
    DELETE FROM vpp_signing    WHERE site_id IN (200, 201, 202);
    DELETE FROM bill_item      WHERE bill_id  IN (SELECT id FROM bill_daily  WHERE site_id IN (200, 201, 202));
    DELETE FROM bill_daily     WHERE site_id IN (200, 201, 202);
    DELETE FROM revenue_daily  WHERE site_id IN (200, 201, 202);
    DELETE FROM charge_session WHERE site_id IN (200, 201, 202);
    DELETE FROM evcs_pricing   WHERE site_id IN (200, 201, 202);
    DELETE FROM dispatch_strategy WHERE site_id IN (200, 201, 202);
    DELETE FROM device_telemetry WHERE device_sn LIKE 'DEMO-%';
    DELETE FROM user_site      WHERE user_id IN (SELECT id FROM sys_user WHERE username IN ('demo_ops', 'demo_view'));
    DELETE FROM sys_user_role  WHERE user_id IN (SELECT id FROM sys_user WHERE username IN ('demo_ops', 'demo_view'));
    DELETE FROM sys_user       WHERE username IN ('demo_ops', 'demo_view');
    DELETE FROM device_instance WHERE sn LIKE 'DEMO-%';
    DELETE FROM site            WHERE id IN (200, 201, 202);
END $$;
