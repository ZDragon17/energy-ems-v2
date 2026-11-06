package com.energy.common.realtime;

import com.energy.common.observability.BusinessMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * SSE 撤权收敛（无 Spring，身份校验可注入）：
 * 失效会话的连接被关闭且不再发送业务帧；有效会话正常收到业务帧（payload 不变）；
 * 巡检关闭 token 已失效的空闲连接。
 *
 * <p>发送在虚拟线程上异步执行，因此用轮询断言而不是 Mockito timeout（跨线程
 * 轮询可见性不稳定）。</p>
 */
class RealtimePushServiceTest {

    /** 身份校验固定返回指定结果的测试替身。 */
    private RealtimePushService service(boolean identityValid) {
        return new RealtimePushService(mock(BusinessMetrics.class), new ObjectMapper()) {
            @Override
            boolean identityValid(Client client) {
                return identityValid;
            }
        };
    }

    @SuppressWarnings("unchecked")
    private void register(RealtimePushService svc, RealtimePushService.Client client) {
        CopyOnWriteArrayList<RealtimePushService.Client> clients =
                (CopyOnWriteArrayList<RealtimePushService.Client>) ReflectionTestUtils.getField(svc, "clients");
        assertTrue(clients != null);
        clients.add(client);
    }

    private void awaitComplete(SseEmitter emitter) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 2_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                verify(emitter, times(1)).complete();
                return;
            } catch (AssertionError retry) {
                Thread.sleep(20);
            }
        }
        verify(emitter, times(1)).complete();
    }

    private void awaitSend(SseEmitter emitter) throws Exception {
        long deadline = System.currentTimeMillis() + 2_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                verify(emitter, atLeastOnce()).send(any(SseEmitter.SseEventBuilder.class));
                return;
            } catch (AssertionError retry) {
                Thread.sleep(20);
            }
        }
        verify(emitter, atLeastOnce()).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void disconnectTokenClosesEmitterAndRegistryIsIdempotent() throws Exception {
        RealtimePushService svc = service(true);
        SseEmitter emitter = mock(SseEmitter.class);
        register(svc, new RealtimePushService.Client(emitter, 1L, Set.of(), 42L, "t-1"));

        svc.disconnectToken("t-1");
        awaitComplete(emitter);
        svc.disconnectToken("t-1");
        verify(emitter, times(1)).complete();
    }

    @Test
    void revokedTokenSuppressesBusinessFrames() throws Exception {
        RealtimePushService svc = service(false);
        SseEmitter emitter = mock(SseEmitter.class);
        register(svc, new RealtimePushService.Client(emitter, 1L, Set.of(100L), 42L, "t-1"));

        svc.alertFired(1L, 100L, 9L, 9L, 9001L, "info", "m", 1, "revoked");
        awaitComplete(emitter);
        verify(emitter, never()).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void validTokenStillReceivesFrames() throws Exception {
        RealtimePushService svc = service(true);
        SseEmitter emitter = mock(SseEmitter.class);
        register(svc, new RealtimePushService.Client(emitter, 1L, Set.of(100L), 42L, "t-1"));

        svc.alertFired(1L, 100L, 9L, 9L, 9001L, "info", "m", 1, "ok");
        awaitSend(emitter);
        verify(emitter, never()).complete();
    }

    @Test
    void otherTenantFramesAreFilteredBySubscriptionSnapshot() throws Exception {
        RealtimePushService svc = service(true);
        SseEmitter emitter = mock(SseEmitter.class);
        register(svc, new RealtimePushService.Client(emitter, 1L, Set.of(), 42L, "t-1"));

        svc.alertFired(2L, 100L, 9L, 9L, 9002L, "info", "m", 1, "other-tenant");
        Thread.sleep(300);
        verify(emitter, never()).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    void inspectorClosesConnectionsWhoseTokenIsGone() throws Exception {
        RealtimePushService svc = service(false);
        SseEmitter emitter = mock(SseEmitter.class);
        register(svc, new RealtimePushService.Client(emitter, 1L, Set.of(), 42L, "t-gone"));

        svc.inspectIdentities();
        awaitComplete(emitter);
    }

    @Test
    void closedClientSkipsQueuedSend() throws Exception {
        RealtimePushService svc = service(true);
        SseEmitter emitter = mock(SseEmitter.class);
        RealtimePushService.Client client = new RealtimePushService.Client(emitter, 1L, Set.of(100L), 42L, "t-1");
        register(svc, client);
        // 关流后再发布：closed 标记使排队/后续发送直接跳过
        svc.disconnectToken("t-1");
        svc.alertFired(1L, 100L, 9L, 9L, 9003L, "info", "m", 1, "after-close");
        awaitComplete(emitter);
        verify(emitter, never()).send(any(SseEmitter.SseEventBuilder.class));
    }
}
