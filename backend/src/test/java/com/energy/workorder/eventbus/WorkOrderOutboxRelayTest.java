package com.energy.workorder.eventbus;

import com.energy.workorder.mapper.WorkOrderOutboxMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.mockito.Mockito.*;

/** 中继编排测试。SQL 状态转换由 OutboxRelayIT 使用 PostgreSQL 验证。 */
@ExtendWith(MockitoExtension.class)
class WorkOrderOutboxRelayTest {
    private static final long ID = 42L;
    private static final String TOPIC = "test-workorder";
    private static final String KEY = "1:12";
    private static final String PAYLOAD = "{\"id\":12}";

    @Mock private WorkOrderOutboxMapper outbox;
    @Mock private KafkaTemplate<String, String> kafka;
    @Mock private PlatformTransactionManager transactions;
    @Mock private CompletableFuture<SendResult<String, String>> acknowledgement;

    private WorkOrderOutboxRelay relay;
    private final SimpleTransactionStatus claimTransaction = new SimpleTransactionStatus();
    private UUID claimToken;

    @BeforeEach
    void setUp() {
        relay = new WorkOrderOutboxRelay(outbox, kafka, new TransactionTemplate(transactions));
        ReflectionTestUtils.setField(relay, "topic", TOPIC);
        when(transactions.getTransaction(any())).thenReturn(claimTransaction);
        // 发送前租约复验默认通过（残余 369 行收口新增的安全步骤）。
        // lenient：部分用例在 renew 阶段就跳过，不会调用到 assert。
        lenient().when(outbox.assertLeaseValid(anyLong(), any(UUID.class))).thenReturn(1);
        when(outbox.claimBatch(any(UUID.class))).thenAnswer(call -> {
            claimToken = call.getArgument(0);
            return List.of(Map.of("id", ID, "tenant_id", 1L, "order_id", 12L, "payload", PAYLOAD));
        });
    }

    @Test
    void commitsClaimAndRenewsBeforeSendingThenMarksPublishedAfterAck() throws Exception {
        when(outbox.renewLease(eq(ID), any(UUID.class))).thenReturn(1);
        when(outbox.markPublished(eq(ID), any(UUID.class))).thenReturn(1);
        when(kafka.send(TOPIC, KEY, PAYLOAD)).thenReturn(acknowledgement);

        relay.relay();

        var order = inOrder(outbox, transactions, kafka, acknowledgement);
        order.verify(outbox).claimBatch(claimToken);
        order.verify(transactions).commit(claimTransaction);
        order.verify(outbox).renewLease(ID, claimToken);
        order.verify(kafka).send(TOPIC, KEY, PAYLOAD);
        order.verify(acknowledgement).get(5, TimeUnit.SECONDS);
        order.verify(outbox).markPublished(ID, claimToken);
        verify(outbox, never()).scheduleRetry(anyLong(), any(UUID.class));
    }

    @Test
    void skipsSendingAndWriteBackWhenRenewalLosesLease() {
        when(outbox.renewLease(eq(ID), any(UUID.class))).thenReturn(0);

        relay.relay();

        verify(outbox).renewLease(ID, claimToken);
        verifyNoInteractions(kafka);
        verify(outbox, never()).markPublished(anyLong(), any(UUID.class));
        verify(outbox, never()).scheduleRetry(anyLong(), any(UUID.class));
    }

    @Test
    void skipsSendWhenLeaseExpiredAfterRenewalBeforeBrokerAck() throws Exception {
        // 复现残余 369：renew 成功，但挂起后租约过期 → assert 复验失败 → 不发送
        when(outbox.renewLease(eq(ID), any(UUID.class))).thenReturn(1);
        when(outbox.assertLeaseValid(eq(ID), any(UUID.class))).thenReturn(0);

        relay.relay();

        verify(outbox).renewLease(ID, claimToken);
        verify(outbox).assertLeaseValid(ID, claimToken);
        verifyNoInteractions(kafka);
        verify(outbox, never()).markPublished(anyLong(), any(UUID.class));
    }

    @Test
    void schedulesRetryWithClaimTokenWhenKafkaRejectsSend() {
        when(outbox.renewLease(eq(ID), any(UUID.class))).thenReturn(1);
        when(kafka.send(TOPIC, KEY, PAYLOAD))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker unavailable")));

        relay.relay();

        var order = inOrder(outbox, kafka);
        order.verify(kafka).send(TOPIC, KEY, PAYLOAD);
        order.verify(outbox).scheduleRetry(ID, claimToken);
        verify(outbox, never()).markPublished(anyLong(), any(UUID.class));
    }
}
