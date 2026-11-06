package com.energy.common.realtime;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.observability.BusinessMetrics;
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
 * 站点的事件不会到达该连接（管理员撤销权限后既有连接仍按旧快照直到断开，连接有
 * 心跳探活 + 上限兜底）。telemetry.tick 只含帧数不含数据，全租户广播。</p>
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

    private final CopyOnWriteArrayList<Client> clients = new CopyOnWriteArrayList<>();
    private final BusinessMetrics metrics;
    private final ObjectMapper objectMapper;

    /** SSE 发送执行器：虚拟线程按任务创建，阻塞/慢 IO 不占用平台线程 */
    private final ExecutorService sendExec = Executors.newVirtualThreadPerTaskExecutor();

    /** 一条订阅：连接 + 订阅时刻的租户/可见站点快照 */
    private record Client(SseEmitter emitter, Long tenantId, Set<Long> siteIds) {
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
        Client client = new Client(emitter, TenantContext.getTenantId(), TenantContext.getVisibleSiteIds());
        emitter.onCompletion(() -> remove(client));
        emitter.onTimeout(() -> remove(client));
        emitter.onError(e -> remove(client));
        // 先注册再发首帧：send 失败触发 onError 时 remove 才能生效（复审 P2-5）
        clients.add(client);
        metrics.setRealtimeClients(clients.size());
        sendToClient(client, SseEmitter.event().name("connected").data("\"ok\""));
        log.debug("SSE 订阅: tenantId={}, siteCount={}, clients={}", client.tenantId(),
                client.siteIds() == null ? -1 : client.siteIds().size(), clients.size());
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
        publish("telemetry.tick", null, null, java.util.Map.of("frames", frames));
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
            sendToClient(client, SseEmitter.event().name(event).data(json));
        }
    }

    /** 事件对接收方是否可见：租户一致 且（不限站点 或 站点在订阅快照内） */
    private boolean visible(Client client, Long tenantId, Long siteId) {
        if (tenantId != null && !Objects.equals(client.tenantId(), tenantId)) {
            return false;
        }
        if (siteId == null) {
            return true;
        }
        Set<Long> allowed = client.siteIds();
        // siteIds == null（超管/系统上下文）全站可见；空集 fail-closed（与列表口径一致）
        return allowed == null || allowed.contains(siteId);
    }

    /**
     * 异步发送：虚拟线程上执行，5s 未完成视为死连接摘除。
     * SseEmitter.send 内部同步锁，同一连接的并发 send（推送 vs 心跳）安全。
     */
    private void sendToClient(Client client, SseEmitter.SseEventBuilder builder) {
        java.util.concurrent.CompletableFuture
                .supplyAsync(() -> {
                    try {
                        client.emitter().send(builder);
                        return true;
                    } catch (Exception e) {
                        remove(client);
                        return false;
                    }
                }, sendExec)
                .orTimeout(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .exceptionally(timeout -> {
                    remove(client);
                    return false;
                });
    }

    /** 心跳探活（异步发送，调度线程零阻塞）：注释行不触发前端事件解析，失败即摘除 */
    @Scheduled(fixedDelay = HEARTBEAT_MILLIS)
    public void heartbeat() {
        for (Client client : clients) {
            sendToClient(client, SseEmitter.event().comment("ping"));
        }
    }

    private void remove(Client client) {
        if (clients.remove(client)) {
            metrics.setRealtimeClients(clients.size());
        }
    }
}
