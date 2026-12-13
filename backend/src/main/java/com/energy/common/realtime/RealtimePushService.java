package com.energy.common.realtime;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.observability.BusinessMetrics;
import com.energy.common.support.ClusterSignals;
import org.springframework.context.event.EventListener;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * SSE 实时推送（登录用户事件流，单实例进程内注册表）。
 *
 * <p>为什么选 SSE 而不是 WebSocket：单向服务端推送场景（告警/工单变更/刷新信号）
 * 用 spring-web 自带的 {@link SseEmitter} 即可，零新增依赖；浏览器端 EventSource
 * 无法携带 Authorization 头，前端用 fetch 流式实现（frontend/src/api/realtime.ts）。</p>
 *
 * <p><b>发送模型（异构复审 P0 修正）</b>：publish 绝不在业务线程/事务内同步 send——
 * 慢客户端会把内核发送缓冲写满、send 长期阻塞，占死 Tomcat 工作线程甚至拖垮事务。
 * 所有 send（含心跳）投递到虚拟线程执行器：阻塞只发生在虚拟线程上，单次 send
 * 5s 超时未完成即摘除连接。业务事务内的推送经 {@link #afterCommit} 注册到
 * 事务提交后执行，回滚不会产生"幽灵事件"。</p>
 *
 * <p>订阅即快照：建立连接时固化租户与可见站点集，后续推送按快照过滤——他租户/无权
 * 站点的事件不会到达该连接。telemetry.tick 只含帧数不含数据，全租户广播。</p>
 *
 * <p><b>撤权收敛（权限闭环 A1）</b>：连接持有订阅者身份（userId + 原 token）。
 * 本实例注销经 {@link SaTokenRealtimeListener} 即时关流；远端实例注销后共享 Redis
 * 会话已失效——每个业务帧/心跳发送前用原 token 查 {@code StpUtil.getLoginIdByToken}
 * 校验仍映射到订阅者，失配即关流（不在虚拟线程调依赖请求上下文的 API）；空闲连接由
 * 身份巡检（{@link #IDENTITY_SCAN_MILLIS} 周期）兜底关闭。复审 PF-12 后业务帧校验
 * 带 1s token memo（逐帧点查改 1s 窗口复用），远端撤权最坏收敛 ~6s（巡检 5s + memo 1s）。
 * 事件名与 payload 不变。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RealtimePushService {

    /** 连接上限：防御前端失控重连或恶意占用；正常页面单标签 1 条连接 */
    static final int MAX_CLIENTS = 2000;
    /** 心跳周期（毫秒）：Nginx 等代理默认 60s 读超时，30s 注释行足以保活 */
    static final long HEARTBEAT_MILLIS = 30_000;
    /** 单次 send 超时：超时即视为死连接摘除（防慢客户端长期占用虚拟线程） */
    static final long SEND_TIMEOUT_SECONDS = 5;
    /** 连接身份巡检周期（毫秒）：远端实例注销后空闲流的最长残留时间 */
    static final long IDENTITY_SCAN_MILLIS = 5_000;

    private final CopyOnWriteArrayList<Client> clients = new CopyOnWriteArrayList<>();
    private final BusinessMetrics metrics;
    private final ObjectMapper objectMapper;

    /** SSE 发送执行器：虚拟线程按任务创建，阻塞/慢 IO 不占用平台线程 */
    private final ExecutorService sendExec = Executors.newVirtualThreadPerTaskExecutor();

    /**
     * 一条订阅：连接 + 订阅时刻的租户/可见站点快照 + 订阅者身份（进程内连接元数据，
     * 不出现在 SSE payload；token 只内存持有，禁止写日志）。
     */
    static final class Client {
        final SseEmitter emitter;
        final Long tenantId;
        final Set<Long> siteIds;
        final Long userId;
        final String token;
        /** 关流标记：置位后任何 send 跳过；CAS 保证 complete 只执行一次 */
        final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean(false);

        Client(SseEmitter emitter, Long tenantId, Set<Long> siteIds, Long userId, String token) {
            this.emitter = emitter;
            this.tenantId = tenantId;
            this.siteIds = siteIds;
            this.userId = userId;
            this.token = token;
        }
    }

    @PostConstruct
    void registerGauge() {
        metrics.registerRealtimeClientsGauge();
    }

    /**
     * 建立事件流（须已登录；调用方为 RealtimeController）。
     *
     * <p>首帧发送失败（客户端已断开）时由 sendToClient 静默摘除并正常返回 emitter，
     * <b>不抛异常</b>——异常上抛会让全局处理器往已 preset 为 text/event-stream 的响应里
     * 写 Result JSON，产生 HttpMessageNotWritableException 噪音（运行时实证）。</p>
     *
     * @return SSE emitter（无服务端超时，靠心跳探活摘除断连）
     */
    public SseEmitter subscribe() {
        if (clients.size() >= MAX_CLIENTS) {
            throw new BusinessException(429, "实时连接数已达上限，请稍后重试");
        }
        SseEmitter emitter = new SseEmitter(0L);
        Client client = new Client(emitter, TenantContext.getTenantId(), TenantContext.getVisibleSiteIds(),
                TenantContext.getUserId(), cn.dev33.satoken.stp.StpUtil.getTokenValue());
        emitter.onCompletion(() -> remove(client));
        emitter.onTimeout(() -> remove(client));
        emitter.onError(e -> remove(client));
        // 先注册再发首帧：send 失败触发 onError 时 remove 才能生效（复审 P2-5）
        clients.add(client);
        metrics.setRealtimeClients(clients.size());
        sendToClient(client, SseEmitter.event().name("connected").data("\"ok\""), false);
        log.debug("SSE 订阅: tenantId={}, siteCount={}, userId={}, clients={}", client.tenantId,
                client.siteIds == null ? -1 : client.siteIds.size(), client.userId, clients.size());
        return emitter;
    }

    /**
     * 告警触发事件（NotifyNode 调用；payload 为告警记录摘要）。
     */
    public void alertFired(Long tenantId, Long siteId, Long deviceId, Long ruleId, Long recordId,
                           String level, String metric, Object value, String message) {
        LinkedHashMap<String, Object> data = new LinkedHashMap<>();
        data.put("id", recordId);
        data.put("ruleId", ruleId);
        data.put("level", level);
        data.put("metric", metric);
        data.put("value", value);
        data.put("message", message);
        data.put("siteId", siteId);
        data.put("deviceId", deviceId);
        publish("alert.fired", tenantId, siteId, data);
    }

    /**
     * 遥测冲刷信号（TelemetryBuffer 调用）：只广播帧数，前端据此触发各自页面的刷新。
     * 全租户广播（无数据体，无泄露面）。
     */
    public void telemetryTick(int frames) {
        long now = System.currentTimeMillis();
        long previous = lastTelemetryTick.get();
        if (now - previous >= 1000 && lastTelemetryTick.compareAndSet(previous, now)) {
            publish("telemetry.tick", null, null, java.util.Map.of("frames", frames));
        }
    }

    private final java.util.concurrent.atomic.AtomicLong lastTelemetryTick = new java.util.concurrent.atomic.AtomicLong();

    @EventListener
    public void onClusterTelemetryTick(ClusterSignals.TelemetryTick tick) {
        telemetryTick(tick.frames());
    }

    /**
     * 工单变更事件（WorkOrderService 在事务提交后调用）。
     */
    public void workOrderChanged(Long tenantId, Long siteId, Long workOrderId, String status, String action) {
        LinkedHashMap<String, Object> data = new LinkedHashMap<>();
        data.put("id", workOrderId);
        data.put("status", status);
        data.put("action", action);
        publish("workorder.changed", tenantId, siteId, data);
    }

    /**
     * 事务安全的推送入口：存在活动事务时注册到提交后执行（回滚不发幽灵事件，复审 P2-4），
     * 无事务（如告警评估链）立即推送。推送本身异步，调用方零阻塞。
     */
    public void afterCommit(String event, Long tenantId, Long siteId, Object data) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publish(event, tenantId, siteId, data);
                }
            });
        } else {
            publish(event, tenantId, siteId, data);
        }
    }

    /**
     * 关闭指定 token 的全部连接（Sa-Token 注销/踢下线/顶替回调入口）。
     *
     * @param token 失效的会话 token
     */
    public void disconnectToken(String token) {
        if (token == null) {
            return;
        }
        for (Client client : clients) {
            if (token.equals(client.token)) {
                disconnect(client);
            }
        }
    }

    /** 关闭指定用户的全部连接（按订阅身份兜底，token 对不上时使用）。 */
    public void disconnectUser(Long userId) {
        if (userId == null) {
            return;
        }
        for (Client client : clients) {
            if (userId.equals(client.userId)) {
                disconnect(client);
            }
        }
    }

    /** 关闭指定租户的全部连接（租户停用联动）。 */
    public void disconnectTenant(Long tenantId) {
        if (tenantId == null) {
            return;
        }
        for (Client client : clients) {
            if (tenantId.equals(client.tenantId)) {
                disconnect(client);
            }
        }
    }

    /**
     * 原子关流：先置 closed 摘注册表，再在发送执行器上完成 emitter——
     * 完成 IO 放在虚拟线程，撤权请求不被慢客户端阻塞。
     */
    private void disconnect(Client client) {
        if (!client.closed.compareAndSet(false, true)) {
            return;
        }
        if (clients.remove(client)) {
            metrics.setRealtimeClients(clients.size());
        }
        CompletableFuture.runAsync(client.emitter::complete, sendExec);
    }

    /**
     * 原 token 是否仍映射到订阅者（撤权收敛的判据）。
     * 会话存储故障时 fail-open（不因 Redis 抖动误杀全量在线流；
     * 撤权事实仍会在下一个巡检周期收敛）。
     */
    /** 复审 PF-12：token 身份校验 1s 本地 memo——每业务帧一次 Redis 点查在
     *  2000 连接×1Hz 下是 ~2000 GET/s；撤权收敛已有双兜底（本实例注销监听器即时 +
     *  5s 巡检扫描），memo 窗口内多发的帧为低敏感业务推送，无实质影响 */
    private static final long IDENTITY_MEMO_TTL_MS = 1_000;
    private final java.util.concurrent.ConcurrentHashMap<String, Long> identityMemo =
            new java.util.concurrent.ConcurrentHashMap<>();

    boolean identityValid(Client client) {
        if (client.token == null || client.userId == null) {
            return true;
        }
        long now = System.currentTimeMillis();
        Long checkedAt = identityMemo.get(client.token);
        if (checkedAt != null && now - checkedAt < IDENTITY_MEMO_TTL_MS) {
            return true;
        }
        boolean ok;
        try {
            Object loginId = cn.dev33.satoken.stp.StpUtil.getLoginIdByToken(client.token);
            ok = loginId != null && String.valueOf(loginId).equals(String.valueOf(client.userId));
        } catch (Exception e) {
            log.warn("SSE 身份校验异常（fail-open，待巡检收敛）");
            return true;
        }
        if (ok) {
            identityMemo.put(client.token, now);
            if (identityMemo.size() > 5000) {
                identityMemo.values().removeIf(t -> now - t > IDENTITY_MEMO_TTL_MS * 5);
            }
        } else {
            identityMemo.remove(client.token);
        }
        return ok;
    }

    /**
     * 连接身份巡检：扫描工作异步执行（调度触发器不阻塞共享任务池）；
     * 会话已失效的连接即关流。本实例注销已由监听器即时处理，此巡检
     * 主要收敛远端实例注销后的空闲流。
     */
    @Scheduled(fixedDelay = IDENTITY_SCAN_MILLIS)
    public void inspectIdentities() {
        if (clients.isEmpty()) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            for (Client client : clients) {
                if (!identityValid(client)) {
                    disconnect(client);
                }
            }
        }, sendExec);
    }

    /**
     * 向匹配的连接推送事件（异步发送，调用方立即返回）。
     * tenantId 为 null 表示全租户广播；siteId 为 null 表示不限站点。
     */
    private void publish(String event, Long tenantId, Long siteId, Object data) {
        metrics.realtimeEvent(event);
        if (clients.isEmpty()) {
            return;
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            log.warn("实时事件序列化失败, event={}", event, e);
            return;
        }
        for (Client client : clients) {
            if (!visible(client, tenantId, siteId)) {
                continue;
            }
            sendToClient(client, SseEmitter.event().name(event).data(json), true);
        }
    }

    /** 事件对接收方是否可见：租户一致 且（不限站点 或 站点在订阅快照内） */
    private boolean visible(Client client, Long tenantId, Long siteId) {
        if (tenantId != null && !Objects.equals(client.tenantId, tenantId)) {
            return false;
        }
        if (siteId == null) {
            return true;
        }
        Set<Long> allowed = client.siteIds;
        // siteIds == null（超管/系统上下文）全站可见；空集 fail-closed（与列表口径一致）
        return allowed == null || allowed.contains(siteId);
    }

    /**
     * 异步发送：虚拟线程上执行，5s 未完成视为死连接摘除。
     * SseEmitter.send 内部同步锁，同一连接的并发 send（推送 vs 心跳）安全。
     *
     * @param checkSession true=发送前校验会话仍有效（业务帧/心跳；关流即跳过），
     *                     false=跳过校验（订阅首帧，刚通过登录校验）
     */
    private void sendToClient(Client client, SseEmitter.SseEventBuilder builder, boolean checkSession) {
        CompletableFuture.supplyAsync(() -> {
            try {
                if (client.closed.get()) {
                    return false;
                }
                if (checkSession && !identityValid(client)) {
                    // 撤权前排队但尚未发送的任务直接跳过，不再开始发送新业务帧
                    disconnect(client);
                    return false;
                }
                client.emitter.send(builder);
                return true;
            } catch (Exception e) {
                disconnect(client);
                return false;
            }
        }, sendExec)
                .orTimeout(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .exceptionally(timeout -> {
                    disconnect(client);
                    return false;
                });
    }

    /** 心跳探活（异步发送，调度线程零阻塞）：注释行不触发前端事件解析，失败即摘除 */
    @Scheduled(fixedDelay = HEARTBEAT_MILLIS)
    public void heartbeat() {
        for (Client client : clients) {
            sendToClient(client, SseEmitter.event().comment("ping"), true);
        }
    }

    private void remove(Client client) {
        if (clients.remove(client)) {
            metrics.setRealtimeClients(clients.size());
        }
    }
}
