package com.energy.workorder.eventbus;

import com.energy.workorder.mapper.WorkOrderOutboxMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 工单事件 outbox 中继（V77，横向扩展批次 v4.1 §1）。
 *
 * <p>at-least-once 投递：业务事务只写 outbox（同事务原子），本中继把 pending 行
 * 经 Kafka 扇出到各实例 SSE。各实例用 SKIP LOCKED 并行认领、用令牌校验投递结果写回。</p>
 *
 * <p>每轮最多发送 8 行。认领有效期 90 秒，每行发送前校验令牌并续租 30 秒。
 * 单行配置包括最多 3 秒元数据等待和 5 秒确认等待。失败退避封顶 1 小时，20 次后进入 parked。</p>
 *
 * <p>顺序性声明：同订单事件可能乱序到达（并行认领+退避交错）；SSE 载荷带
 * orderId/status/action，前端按 order 列表刷新为最终一致，不依赖事件顺序。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "energy.bus.enabled", havingValue = "true")
public class WorkOrderOutboxRelay {

    private final WorkOrderOutboxMapper outboxMapper;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionTemplate tx;

    public WorkOrderOutboxRelay(WorkOrderOutboxMapper outboxMapper,
                                @Qualifier("workOrderOutboxKafkaTemplate") KafkaTemplate<String, String> kafkaTemplate,
                                TransactionTemplate tx) {
        this.outboxMapper = outboxMapper;
        this.kafkaTemplate = kafkaTemplate;
        this.tx = tx;
    }

    @Value("${energy.bus.topic-workorder:energy.workorder}")
    private String topic;

    /** 调度线程每轮只处理一批。先提交认领事务，再联系 broker。 */
    @Scheduled(fixedDelay = 2000L, initialDelay = 10_000L)
    public void relay() {
        try {
            int parked = outboxMapper.sweepParked();
            if (parked > 0) {
                log.warn("workorder outbox: {} row(s) parked after 20 attempts", parked);
            }
        } catch (Exception e) {
            log.warn("workorder outbox sweep failed: {}", e.getMessage());
        }
        UUID token = UUID.randomUUID();
        List<Map<String, Object>> batch = tx.execute(status -> outboxMapper.claimBatch(token));
        if (batch != null) {
            for (Map<String, Object> row : batch) {
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                sendOne(token, row);
            }
        }
    }

    /** 单行发送：续租（F2）→ Kafka 发送（acks=all 由模板配置）→ 令牌写回。 */
    private void sendOne(UUID token, Map<String, Object> row) {
        Long id = ((Number) row.get("id")).longValue();
        String key = row.get("tenant_id") + ":" + row.get("order_id");
        String payload = String.valueOf(row.get("payload"));
        try {
            int renewed = outboxMapper.renewLease(id, token);
            if (renewed == 0) {
                log.info("workorder outbox: lease lost before send, skip id={}", id);
                return;
            }
            // 发送前最后复验：renew 后若被挂起至租约过期（或他实例接管换令牌），放弃发送。
            // 重复投递由他实例依据 at-least-once 继续，避免过期持有者写脏。
            if (outboxMapper.assertLeaseValid(id, token) == 0) {
                log.info("event=workorder.outbox.lease.expired.before.send id={}", id);
                return;
            }
            kafkaTemplate.send(topic, key, payload).get(5, TimeUnit.SECONDS);
            if (outboxMapper.markPublished(id, token) == 0) {
                log.warn("event=workorder.outbox.ack.stale id={}", id);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("event=workorder.outbox.send.failed id={} cause={}", id, e.getClass().getSimpleName());
            try {
                outboxMapper.scheduleRetry(id, token);
            } catch (Exception ex) {
                log.warn("workorder outbox retry schedule failed id={}: {}", id, ex.getMessage());
            }
        }
    }
}
