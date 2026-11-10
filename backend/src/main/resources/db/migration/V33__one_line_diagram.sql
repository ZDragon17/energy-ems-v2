-- V33: 一次图系统（完整编辑器 v1）
-- 影响范围：新增 1 表 + 2 行菜单 + 绑定，不改既有表/数据。
-- 回滚：DELETE FROM sys_role_menu WHERE menu_id IN (75, 76);
--      DELETE FROM sys_menu WHERE id IN (75, 76);
--      DROP TABLE IF EXISTS one_line_diagram;

CREATE TABLE IF NOT EXISTS one_line_diagram (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT       NOT NULL DEFAULT 1,
    site_id        BIGINT       NOT NULL,
    name           VARCHAR(128) NOT NULL,
    svg_json       TEXT         NOT NULL,               -- 编辑态 {nodes:[],links:[]}（结构校验见 OneLineDiagramService）
    published_json TEXT,                                -- 发布态（空=未发布）
    publish_time   TIMESTAMP,
    enabled        SMALLINT     NOT NULL DEFAULT 1,
    deleted        SMALLINT     NOT NULL DEFAULT 0,
    create_time    TIMESTAMP    NOT NULL DEFAULT now(),
    update_time    TIMESTAMP    NOT NULL DEFAULT now(),
    UNIQUE (site_id, name)
);
CREATE INDEX IF NOT EXISTS idx_one_line_site ON one_line_diagram(site_id);
COMMENT ON TABLE one_line_diagram IS '一次图：站点电气主接线图（图元+拓扑+点位绑定），草稿/发布两态';

INSERT INTO sys_menu (id, parent_id, name, type, path, sort) VALUES
    (75, 2, '一次图设计器', 'C', '/oneline', 9),
    (76, 2, '一次图运行',  'C', '/oneline-view', 10)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, m.id FROM sys_menu m WHERE m.id IN (75, 76)
ON CONFLICT DO NOTHING;
