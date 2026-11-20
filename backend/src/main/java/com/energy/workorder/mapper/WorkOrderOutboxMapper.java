package com.energy.workorder.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 工单事件 outbox Mapper（V77，横向扩展批次 v4.1 §1）。
 *
 * <p>写路径：{@code WorkOrderService.recordEvent} 在业务事务内同时写
 * work_order_event（留痕）与 work_order_event_outbox（投递）——bus 关闭时
 * published_at 直接置 now()（无需投递），bus 开启时置 pending 由中继异步投递。
 * 事务原子性保证「留痕与投递意图共存亡」。</p>
 *
 * <p>中继读路径：SKIP LOCKED 认领（租约 claimed_until + 令牌 claim_token），
 * 发送后令牌 CAS 写回 published_at；失败退避 next_attempt_at 指数增长封顶 1h，
 * attempts≥20 清扫置 parked。</p>
 */
public interface WorkOrderOutboxMapper {

    /** 业务事务内写 outbox 行：bus 关闭直接标已发布（now()），开启置 pending。 */
    @Insert("""
            INSERT INTO work_order_event_outbox
                (order_id, tenant_id, site_id, action, payload, publish_state, published_at, create_time)
            VALUES
                (#{orderId}, #{tenantId}, #{siteId}, #{action}, #{payload}, 'pending',
                 CASE WHEN #{markPublished} THEN now() ELSE NULL END, now())
            """)
    int insertOutbox(@Param("orderId") Long orderId, @Param("tenantId") Long tenantId,
                     @Param("siteId") Long siteId, @Param("action") String action,
                     @Param("payload") String payload, @Param("markPublished") boolean markPublished);

    /**
     * 认领一批待投递行（FOR UPDATE SKIP LOCKED + 事务提交后发送）：
     * 必须同时满足 pending、未发布、退避到期、租约不存在或已到期、剩余重试预算。
     * 写回租约与唯一令牌，提交后再发送。
     */
    @Select(value = """
            UPDATE work_order_event_outbox SET
                claimed_until = now() + interval '90 seconds',
                claim_token = #{token},
                publish_attempts = publish_attempts + 1
            WHERE id IN (
                SELECT id FROM work_order_event_outbox
                WHERE published_at IS NULL
                  AND publish_state = 'pending'
                  AND publish_attempts < 20
                  AND (next_attempt_at IS NULL OR next_attempt_at <= now())
                  AND (claimed_until IS NULL OR claimed_until <= now())
                ORDER BY id ASC
                LIMIT 8
                FOR UPDATE SKIP LOCKED
            )
            RETURNING id, order_id, tenant_id, site_id, action, payload, publish_attempts
            """, affectData = true)
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    List<Map<String, Object>> claimBatch(@Param("token") UUID token);

    /** 发前逐行续租 30s（F2：令牌 + 租约未过期双校验）；0 行=已失租跳过该行。 */
    @Update("""
            UPDATE work_order_event_outbox SET claimed_until = now() + interval '30 seconds'
            WHERE id = #{id} AND claim_token = #{token} AND claimed_until > now()
            """)
    int renewLease(@Param("id") Long id, @Param("token") UUID token);

    /** 发送成功写回：令牌 CAS（他实例接管后旧持有者写回 0 行）。 */
    @Update("""
            UPDATE work_order_event_outbox SET
                published_at = now(), publish_state = 'pending', claim_token = NULL,
                claimed_until = NULL, next_attempt_at = NULL
            WHERE id = #{id} AND claim_token = #{token} AND published_at IS NULL
            """)
    int markPublished(@Param("id") Long id, @Param("token") UUID token);

    /** 发送失败退避：指数 2^attempts 分钟封顶 60 分钟；令牌 CAS。 */
    @Update("""
            UPDATE work_order_event_outbox SET
                next_attempt_at = now() + interval '1 minute' * LEAST(power(2, publish_attempts), 60),
                claim_token = NULL, claimed_until = NULL
            WHERE id = #{id} AND claim_token = #{token} AND published_at IS NULL
            """)
    int scheduleRetry(@Param("id") Long id, @Param("token") UUID token);

    /**
     * 每轮清扫（F1）：attempts≥20 且无有效租约的 pending 行置 parked——
     * 豁免持有有效租约的在途行（第 20 次合法认领不被撤销）。
     */
    @Update("""
            UPDATE work_order_event_outbox SET
                publish_state = 'parked', next_attempt_at = NULL,
                claimed_until = NULL, claim_token = NULL
            WHERE publish_state = 'pending' AND published_at IS NULL
              AND publish_attempts >= 20
              AND (claimed_until IS NULL OR claimed_until <= now())
            """)
    int sweepParked();

    /** 人工重放：仅 parked 行可重放，同 UPDATE 撤旧令牌并重置重试预算。 */
    @Update("""
            UPDATE work_order_event_outbox SET
                publish_state = 'pending', publish_attempts = 0,
                next_attempt_at = NULL, claimed_until = NULL, claim_token = NULL
            WHERE id = #{id} AND publish_state = 'parked' AND published_at IS NULL
            """)
    int replay(@Param("id") Long id);
}
