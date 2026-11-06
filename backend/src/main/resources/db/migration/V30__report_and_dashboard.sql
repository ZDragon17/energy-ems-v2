-- V30: 自定义报表模板 + 可配置看板（期 4）
-- 影响范围：仅新增两表，不改既有表/数据。
-- 回滚：DROP TABLE IF EXISTS dashboard_config; DROP TABLE IF EXISTS report_template;
--      （回滚后报表/设计器页不可用，主流程不受影响；已发布大屏回退内置布局）

CREATE TABLE IF NOT EXISTS report_template (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT       NOT NULL DEFAULT 1,
    site_id     BIGINT       NOT NULL,
    name        VARCHAR(128) NOT NULL,
    granularity VARCHAR(8)   NOT NULL DEFAULT 'day',   -- v1 仅 day（完整自然日口径）
    rows_json   TEXT         NOT NULL,                  -- [{"ref":"metric 名","label":"显示名","agg":"SUM|AVG"}]
    enabled     SMALLINT     NOT NULL DEFAULT 1,
    deleted     SMALLINT     NOT NULL DEFAULT 0,
    create_time TIMESTAMP    NOT NULL DEFAULT now(),
    update_time TIMESTAMP    NOT NULL DEFAULT now(),
    UNIQUE (site_id, name)
);
COMMENT ON TABLE report_template IS '自定义报表模板：行=站点遥测指标，列=完整自然日，按行聚合';

CREATE TABLE IF NOT EXISTS dashboard_config (
    id             BIGSERIAL PRIMARY KEY,
    tenant_id      BIGINT       NOT NULL DEFAULT 1,
    name           VARCHAR(128) NOT NULL,
    draft_json     TEXT         NOT NULL,               -- 编辑中布局 {cards:[{id,type,title,x,y,w,h,opts}]}
    published_json TEXT,                                 -- 发布后布局（空=未发布，前端回退内置布局）
    publish_time   TIMESTAMP,
    create_time    TIMESTAMP    NOT NULL DEFAULT now(),
    update_time    TIMESTAMP    NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, name)
);
COMMENT ON TABLE dashboard_config IS '可配置看板：草稿/发布两态（吸收云捷预览-发布设计），画布 1920×1080 像素坐标';
