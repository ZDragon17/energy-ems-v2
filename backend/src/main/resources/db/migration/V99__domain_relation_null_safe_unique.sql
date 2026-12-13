-- V99: domain_relation 唯一键的空值安全化。
--
-- V96 的 uk_domain_relation_identity 取 (tenant_id, relation_type, from_object_id,
-- to_object_id, valid_from)。PostgreSQL 的唯一索引把 NULL 视为互不相等，而
-- valid_from 可空且业务上大量关系不填生效日——结果是同一条拓扑边/分录/编排边
-- 可以重复插入，应用层 createRelation 的 409 兜底永远不会命中。
--
-- 改为对 valid_from 做 COALESCE 到固定哨兵日期后再建唯一索引：
-- 未填生效日的关系彼此视为同一时间段，重复插入被数据库拒绝。
--
-- 幂等：DROP INDEX IF EXISTS / CREATE UNIQUE INDEX IF NOT EXISTS。

DROP INDEX IF EXISTS uk_domain_relation_identity;

CREATE UNIQUE INDEX IF NOT EXISTS uk_domain_relation_identity
    ON domain_relation (
        tenant_id,
        relation_type,
        from_object_id,
        to_object_id,
        COALESCE(valid_from, DATE '0001-01-01')
    );

COMMENT ON INDEX uk_domain_relation_identity IS
    '领域关系唯一键：valid_from 为空时按固定哨兵日期归一，防止空生效日的重复关系（V99）';
