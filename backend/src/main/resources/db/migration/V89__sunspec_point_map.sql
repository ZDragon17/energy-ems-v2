-- 方案 B：后端原生 SunSpec 模型自发现的点位映射。
--
-- 官方模型定义（[ID][L] 头、点位偏移、sunssf 字段）来自 classpath 内置 JSON
-- （src/main/resources/sunspec/models/，直接取自 sunspec/models 官方仓库），
-- 本表只负责"产品 → 模型点位 → 项目 metric + 附加量纲倍率"的可配置映射。
-- SF 地址无需入库：由官方 JSON 的 points[].sf + 模型链运行时偏移算出。
--
-- 与 thing_register_map 分开：后者的 scale 是非负静态值（协议值 × 10^-scale），
-- 无法表达 SunSpec 的运行时 sunssf，也不支持按模型 ID 组织点位。
--
-- 平台共享目录：tenant_id=1，需加入 TenantRowFilterInterceptor.SHARED_CATALOG。
CREATE TABLE IF NOT EXISTS sunspec_point_map (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   BIGINT      NOT NULL DEFAULT 1,
    product_id  BIGINT      NOT NULL,
    model_id    INT         NOT NULL,
    point_name  VARCHAR(64) NOT NULL,
    metric      VARCHAR(64) NOT NULL,
    -- 附加量纲倍率：工程值 × 10^unit_scale（如 Wh→kWh 用 -3）
    unit_scale  INT         NOT NULL DEFAULT 0,
    create_time TIMESTAMP   NOT NULL DEFAULT now(),
    UNIQUE (product_id, model_id, point_name)
);

CREATE INDEX IF NOT EXISTS idx_sunspec_point_map_product
    ON sunspec_point_map (product_id);

COMMENT ON TABLE sunspec_point_map IS
    'SunSpec 原生解码的产品点位映射；模型定义与 sunssf 来自官方 JSON，本表只配置 metric 与量纲';
COMMENT ON COLUMN sunspec_point_map.unit_scale IS
    '附加量纲倍率 10^unit_scale，叠加在运行时 sunssf 之后；如 Wh→kWh 填 -3';
