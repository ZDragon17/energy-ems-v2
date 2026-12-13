-- 复审 CC-01：站点名并发查重无 DB 兜底（0→1 走查实测发生过同名双建，
-- 当时只修了应用层查询侧）。部分唯一索引与 V29/V34/V57 同族：
-- 软删行（deleted=1）不占用名字，可复用；应用层 assertNameUnique 保留作友好 400，
-- 并发败者由索引兜底（DuplicateKeyException → 409，见 SiteServiceImpl.saveSite）。
CREATE UNIQUE INDEX IF NOT EXISTS uk_site_tenant_name
    ON site (tenant_id, name)
    WHERE deleted = 0;
