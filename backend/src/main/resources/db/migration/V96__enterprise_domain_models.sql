-- V96: 常规云端能源管理系统领域模型基座。
--
-- 目标：把此前只靠通用父子节点 / 发票号 / 命令回执表达的领域概念升级为
-- 可查询、可审计、可复用的类型化模型。采用「领域对象 + 类型化关系 + 规则定义」
-- 三层通用结构，避免为九个业务域分别复制九套 CRUD；具体领域语义通过 object_type /
-- rule_type / JSON 属性承载，关系图承载电气拓扑、市场品种、财务分录、控制编排、
-- OTA 灰度、数据质量、多能源平衡、AI 训练与外部系统集成。
--
-- 幂等：全部 CREATE TABLE IF NOT EXISTS / CREATE INDEX IF NOT EXISTS；
--       seed 使用 ON CONFLICT DO NOTHING。无破坏性 DDL。

CREATE TABLE IF NOT EXISTS domain_object (
    id           BIGSERIAL    PRIMARY KEY,
    tenant_id    BIGINT       NOT NULL,
    site_id      BIGINT,
    domain       VARCHAR(32)  NOT NULL,
    object_type  VARCHAR(64)  NOT NULL,
    code         VARCHAR(128) NOT NULL,
    name         VARCHAR(255) NOT NULL,
    -- 结构化属性：字段随领域类型演进，不强改表结构；敏感字段禁止写入
    attributes   JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status       VARCHAR(32)  NOT NULL DEFAULT 'active',
    version      INT          NOT NULL DEFAULT 1,
    effective_from DATE,
    effective_to   DATE,
    created_by   BIGINT,
    create_time  TIMESTAMP    NOT NULL DEFAULT now(),
    update_time  TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_domain_object_identity
    ON domain_object (tenant_id, domain, object_type, code);
CREATE INDEX IF NOT EXISTS idx_domain_object_site
    ON domain_object (tenant_id, site_id, domain, object_type);
CREATE INDEX IF NOT EXISTS idx_domain_object_status
    ON domain_object (tenant_id, domain, status);

COMMENT ON TABLE domain_object IS
    '企业能源领域对象主表：asset/market/finance/control/ota/data_quality/energy/ai/integration';
COMMENT ON COLUMN domain_object.attributes IS
    '类型化属性 JSON：如变压器绕组/断路器开断容量、市场品种、分录科目、OTA 灰度窗口等';

CREATE TABLE IF NOT EXISTS domain_relation (
    id             BIGSERIAL    PRIMARY KEY,
    tenant_id      BIGINT       NOT NULL,
    site_id        BIGINT,
    domain         VARCHAR(32)  NOT NULL,
    relation_type  VARCHAR(64)  NOT NULL,
    from_object_id BIGINT       NOT NULL REFERENCES domain_object(id) ON DELETE CASCADE,
    to_object_id   BIGINT       NOT NULL REFERENCES domain_object(id) ON DELETE CASCADE,
    attributes     JSONB        NOT NULL DEFAULT '{}'::jsonb,
    status         VARCHAR(32)  NOT NULL DEFAULT 'active',
    valid_from     DATE,
    valid_to       DATE,
    create_time    TIMESTAMP    NOT NULL DEFAULT now(),
    CHECK (from_object_id <> to_object_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_domain_relation_identity
    ON domain_relation (tenant_id, relation_type, from_object_id, to_object_id, valid_from);
CREATE INDEX IF NOT EXISTS idx_domain_relation_from
    ON domain_relation (tenant_id, domain, from_object_id, status);
CREATE INDEX IF NOT EXISTS idx_domain_relation_to
    ON domain_relation (tenant_id, domain, to_object_id, status);

COMMENT ON TABLE domain_relation IS
    '领域对象关系图：电气连通性、控制编排边、财务分录借贷、训练数据回流、外部系统映射';

CREATE TABLE IF NOT EXISTS domain_rule (
    id           BIGSERIAL    PRIMARY KEY,
    tenant_id    BIGINT       NOT NULL,
    site_id      BIGINT,
    domain       VARCHAR(32)  NOT NULL,
    rule_type    VARCHAR(64)  NOT NULL,
    code         VARCHAR(128) NOT NULL,
    name         VARCHAR(255) NOT NULL,
    -- expression 为声明式 DSL（当前支持 all/any/not + 属性存在/数值阈值/枚举），
    -- 不执行任意脚本，避免把规则引擎变成远程代码执行入口
    expression   JSONB        NOT NULL,
    severity     VARCHAR(16)  NOT NULL DEFAULT 'info',
    enabled      BOOLEAN      NOT NULL DEFAULT true,
    version      INT          NOT NULL DEFAULT 1,
    create_time  TIMESTAMP    NOT NULL DEFAULT now(),
    update_time  TIMESTAMP
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_domain_rule_identity
    ON domain_rule (tenant_id, domain, rule_type, code, version);
CREATE INDEX IF NOT EXISTS idx_domain_rule_lookup
    ON domain_rule (tenant_id, domain, rule_type, enabled);

COMMENT ON TABLE domain_rule IS
    '声明式领域规则：安全联锁、市场考核、财务对账、数据质量、能效平衡、模型监控等';

CREATE TABLE IF NOT EXISTS domain_event (
    id            BIGSERIAL    PRIMARY KEY,
    tenant_id     BIGINT       NOT NULL,
    site_id       BIGINT,
    domain        VARCHAR(32)  NOT NULL,
    event_type    VARCHAR(64)  NOT NULL,
    object_id     BIGINT       REFERENCES domain_object(id) ON DELETE SET NULL,
    -- 幂等键：重复回调/重放不应产生重复审计或副作用
    event_key     VARCHAR(256) NOT NULL,
    payload       JSONB        NOT NULL DEFAULT '{}'::jsonb,
    outcome       VARCHAR(32)  NOT NULL DEFAULT 'recorded',
    create_time   TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_domain_event_key
    ON domain_event (tenant_id, event_type, event_key);
CREATE INDEX IF NOT EXISTS idx_domain_event_lookup
    ON domain_event (tenant_id, domain, event_type, create_time DESC);

COMMENT ON TABLE domain_event IS
    '领域事件与审计留痕：控制命令、OTA 状态机、市场清算、财务红冲、模型漂移、外部回调';

-- 领域类型字典：把九类缺口的一 etype 固化成可发现的主数据，新增类型须显式登记。
CREATE TABLE IF NOT EXISTS domain_type_catalog (
    domain      VARCHAR(32)  NOT NULL,
    kind        VARCHAR(16)  NOT NULL, -- object / relation / rule / event
    type_code   VARCHAR(64)  NOT NULL,
    description TEXT         NOT NULL,
    PRIMARY KEY (domain, kind, type_code)
);

INSERT INTO domain_type_catalog (domain, kind, type_code, description) VALUES
    ('asset', 'object', 'transformer', '变压器：绕组、容量、电压比、阻抗、分接头'),
    ('asset', 'object', 'breaker', '断路器：开断容量、操作次数、分合状态'),
    ('asset', 'object', 'busbar', '母线：电压等级、额定载流、所属电气岛'),
    ('asset', 'object', 'storage_cluster', '储能簇：串并联结构、额定容量、SOC 边界'),
    ('asset', 'object', 'pcs', 'PCS：功率、充放模式、效率、并离网能力'),
    ('asset', 'object', 'bms', 'BMS：均衡策略、单体电压温度上限、保护阈值'),
    ('asset', 'object', 'thermal_node', '热网节点：供回温度、压力、流量、热焓基准'),
    ('asset', 'relation', 'electrical_connection', '电气连接：从端点到端点，带相序/开关状态'),
    ('asset', 'rule', 'topology_integrity', '拓扑完整性：孤立端点、环路、电压等级不一致'),

    ('market', 'object', 'ancillary_service', '辅助服务品种：调频/备用/爬坡等'),
    ('market', 'object', 'capacity_market', '容量市场：义务量、交割窗口、考核基准'),
    ('market', 'object', 'iso_protocol', 'ISO/RTO 协议与提交窗口'),
    ('market', 'object', 'baseline_method', '基线方法与样本窗口'),
    ('market', 'rule', 'assessment_rule', '考核规则：偏差带、惩罚系数、免考核条件'),
    ('market', 'event', 'market_clearing', '市场清算结果与偏差结算事件'),

    ('finance', 'object', 'receivable', '应收单：客户、账期、到期日'),
    ('finance', 'object', 'payable', '应付单：供应商、账期、到期日'),
    ('finance', 'object', 'gl_account', '总账科目'),
    ('finance', 'object', 'tax_rule', '税费规则与计税基准'),
    ('finance', 'object', 'fx_rate', '多币种汇率与生效日'),
    ('finance', 'object', 'period', '会计账期与封账状态'),
    ('finance', 'relation', 'gl_entry', '总账分录：借方到贷方，带金额与币种'),
    ('finance', 'event', 'red_invoice', '红字发票与退款事件'),
    ('finance', 'rule', 'reconciliation', '总账-明细账-资金账对账规则'),

    ('control', 'object', 'interlock', '安全联锁条件'),
    ('control', 'object', 'device_capability', '设备能力约束：功率/次数/最小间隔'),
    ('control', 'object', 'batch_plan', '批量控制编排'),
    ('control', 'relation', 'control_step', '编排步骤的有向边'),
    ('control', 'rule', 'debounce', '防抖与现场互锁确认规则'),
    ('control', 'event', 'rollback', '失败回滚与现场确认事件'),

    ('ota', 'object', 'firmware', '固件版本、签名与哈希'),
    ('ota', 'object', 'rollout_window', '灰度时间窗与批次比例'),
    ('ota', 'object', 'certificate', '设备证书与轮换计划'),
    ('ota', 'relation', 'download_step', '下载协议步骤：断点续传范围'),
    ('ota', 'rule', 'auto_rollback', '自动回滚条件'),
    ('ota', 'event', 'chunk', '设备侧分片下载进度'),

    ('data_quality', 'object', 'sensor_drift', '传感器漂移模型'),
    ('data_quality', 'object', 'calibration', '标定记录'),
    ('data_quality', 'object', 'completeness_rule', '完整度规则'),
    ('data_quality', 'rule', 'interpolation', '插值策略适用条件'),
    ('data_quality', 'event', 'backfill', '补测审批与执行事件'),

    ('energy', 'object', 'enthalpy', '热焓与压力体积修正参数'),
    ('energy', 'object', 'network_loss', '管网损耗模型'),
    ('energy', 'object', 'equipment_efficiency', '设备效率曲线'),
    ('energy', 'relation', 'energy_balance', '能源平衡边：输入到输出，带转换系数'),

    ('ai', 'object', 'feature_set', '特征仓库数据集'),
    ('ai', 'object', 'training_run', '训练任务与参数快照'),
    ('ai', 'object', 'inference_service', '在线推理服务'),
    ('ai', 'object', 'experiment', 'A/B 实验'),
    ('ai', 'relation', 'data_feedback', '预测结果到训练数据的回流'),
    ('ai', 'rule', 'model_monitor', '模型漂移与告警规则'),

    ('integration', 'object', 'erp', 'ERP 接口'),
    ('integration', 'object', 'scada', 'SCADA/DCS 接口'),
    ('integration', 'object', 'grid_dispatch', '电网调度接口'),
    ('integration', 'object', 'aggregator', '聚合商接口'),
    ('integration', 'object', 'external_service', 'CRM/气象/税务/银行等外部系统'),
    ('integration', 'rule', 'sync_policy', '同步频率、重试与失败隔离策略'),
    ('integration', 'event', 'external_callback', '外部系统回调与幂等留痕')
ON CONFLICT (domain, kind, type_code) DO NOTHING;

COMMENT ON TABLE domain_type_catalog IS '企业能源领域类型字典：领域模型覆盖范围的可查询单一来源';

-- 平台侧管理入口：域模型主数据/规则/事件由 SUPER_ADMIN 维护，
-- 路由 path 已登记 ModuleCatalog.admin；普通角色不会收到该菜单。
INSERT INTO sys_menu (id, parent_id, name, type, path, sort)
VALUES (96, 5, '企业领域模型', 'C', '/admin/enterprise-models', 12)
ON CONFLICT (id) DO NOTHING;

INSERT INTO sys_role_menu (role_id, menu_id)
SELECT 1, 96
ON CONFLICT DO NOTHING;
