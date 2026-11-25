package com.energy.workorder.mapper;

import org.apache.ibatis.annotations.Param;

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
 *
 * <p>自定义 SQL 位于 resources/mapper/workorder/WorkOrderOutboxMapper.xml。</p>
 */
public interface WorkOrderOutboxMapper {

    /** 业务事务内写 outbox 行：bus 关闭直接标已发布（now()），开启置 pending。 */
    int insertOutbox(@Param("orderId") Long orderId, @Param("tenantId") Long tenantId,
                     @Param("siteId") Long siteId, @Param("action") String action,
                     @Param("payload") String payload, @Param("markPublished") boolean markPublished);

    /**
     * 认领一批待投递行（FOR UPDATE SKIP LOCKED + 事务提交后发送）：
     * 必须同时满足 pending、未发布、退避到期、租约不存在或已到期、剩余重试预算。
     * 写回租约与唯一令牌，提交后再发送。
     */
    List<Map<String, Object>> claimBatch(@Param("token") UUID token);

    /**
     * 发前逐行续租（F2：令牌 + 租约未过期双校验）；0 行=已失租跳过该行。
     * 租约窗口 60s > 单次 Kafka 确认等待 5s + 调度抖动，覆盖整个发送临界区
     * （TECH-DEBT 残余 369 行收口：续租后到发送间被挂起不再能在租约过期后发送）。
     */
    int renewLease(@Param("id") Long id, @Param("token") UUID token);

    /**
     * 发送前最后一道原子复验（残余 369 行收口）：令牌仍归属本实例且租约未过期。
     * 用于消除"renewLease 成功后线程被挂起、租约已过期却仍发送"的理论窗口；
     * 0 行=他实例已接管或租约过期，本实例放弃发送（at-least-once 由他实例续投）。
     */
    int assertLeaseValid(@Param("id") Long id, @Param("token") UUID token);

    /** 发送成功写回：令牌 CAS（他实例接管后旧持有者写回 0 行）。 */
    int markPublished(@Param("id") Long id, @Param("token") UUID token);

    /** 发送失败退避：指数 2^attempts 分钟封顶 60 分钟；令牌 CAS。 */
    int scheduleRetry(@Param("id") Long id, @Param("token") UUID token);

    /**
     * 每轮清扫（F1）：attempts≥20 且无有效租约的 pending 行置 parked——
     * 豁免持有有效租约的在途行（第 20 次合法认领不被撤销）。
     */
    int sweepParked();

    /** 人工重放：仅 parked 行可重放，同 UPDATE 撤旧令牌并重置重试预算。 */
    int replay(@Param("id") Long id);
}
