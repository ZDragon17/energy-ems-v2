package com.energy.common.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 业务指标集中出口（M5 可观测）。
 *
 * <p>平台级业务可观测的统一收口：遥测/命令/告警/策略/AI/MQTT 六条链路的
 * 关键事件计数与 Gauge 都经此类注册到 {@link MeterRegistry}（Prometheus 抓取）。
 * 命名空间统一 {@code energy.*}；所有 tag 均为低基数枚举（source/result/level/action/reason），
 * 禁止把 SN/租户/站点等动态值做成 tag（会撑爆时序基数）。</p>
 *
 * <p>低频的跨网络/跨服务调用的耗时与失败由 {@code @Observed}（Micrometer Observation + OTel span）
 * 自动承载（见 DeviceCommandService/AiForecastService/LlmClient）；逐帧热路径（告警评估）
 * 不用 Observation，按冲刷批次计时（{@link #ALERT_EVALUATE_BATCH}）。
 * 本类只负责「事件是否发生、积压多少、批次耗时」这类计数器、计时器与仪表。</p>
 */
@Component
@RequiredArgsConstructor
public class BusinessMetrics {

    /**
     * 遥测上报帧数（source=mqtt|http）。不按 metric 打 tag：metric 名由设备上报、不在白名单内，
     * 作 tag 会被任意指标名无界撑大基数（MQTT 未加载 broker ACL 时可匿名伪造）
     */
    public static final String TELEMETRY_RECEIVED = "energy.telemetry.received";
    /** 队列满丢弃帧数（QoS0 语义，可容忍） */
    public static final String TELEMETRY_DROPPED = "energy.telemetry.dropped";
    /** 批量落库行数 */
    public static final String TELEMETRY_FLUSH_ROWS = "energy.telemetry.flush.rows";
    /** 遥测批次落库失败或冲刷轮次异常中止次数 */
    public static final String TELEMETRY_FLUSH_FAILED = "energy.telemetry.flush.failed";
    /** 批量落库耗时 */
    public static final String TELEMETRY_FLUSH_DURATION = "energy.telemetry.flush.duration";
    /** Redis 实时状态缓存降级次数（cause=circuit-open|redis-error） */
    public static final String TELEMETRY_REDIS_DEGRADED = "energy.telemetry.redis.degraded";
    /**
     * 命令下发结果（result=success 已投递 MQTT | failed 投递失败或 MQTT 未启用仅落日志
     * | rejected 设备不在线被拒）
     */
    public static final String COMMAND_SENT = "energy.command.sent";
    /** 新告警触发（level=urgent|important|info） */
    public static final String ALERT_TRIGGERED = "energy.alert.triggered";
    /** 告警评估批次耗时（每次遥测冲刷对整批帧跑责任链的总耗时） */
    public static final String ALERT_EVALUATE_BATCH = "energy.alert.evaluate.batch";
    /** 告警恢复 */
    public static final String ALERT_RECOVERED = "energy.alert.recovered";
    /** 策略执行拍数（execute-enabled=true 时） */
    public static final String STRATEGY_EXECUTED = "energy.strategy.executed";
    /** 策略跳过（reason=rl|no-mode|mode-disabled|no-params|no-pcs） */
    public static final String STRATEGY_SKIPPED = "energy.strategy.skipped";
    /** 策略产出动作（action=charge|discharge|idle） */
    public static final String STRATEGY_ACTION = "energy.strategy.action";
    /** 策略离线评估落库次数 */
    public static final String STRATEGY_EVALUATED = "energy.strategy.evaluated";
    /** 策略离线评估跳过次数（reason=no-strategy|no-params|no-scheme|no-storage|no-arbitrage|unchanged） */
    public static final String STRATEGY_EVAL_SKIPPED = "energy.strategy.eval.skipped";
    /** MQTT 入站遥测消息数 */
    public static final String MQTT_INBOUND_RECEIVED = "energy.mqtt.inbound.received";
    /** 进程内遥测总线死信数（消费失败重试耗尽后入死信环） */
    public static final String TELEMETRY_BUS_DEAD_LETTERED = "energy.telemetry.bus.deadletter";

    /** 计费任务执行结果（jobType 标签：daily_bill / monthly_bill / daily_revenue） */
    public static final String BILLING_JOB = "energy.billing.job";
    /** SSE 实时推送当前连接数（Gauge） */
    public static final String REALTIME_CLIENTS = "energy.realtime.clients";
    /** SSE 实时推送事件数（event=alert.fired|telemetry.tick|workorder.changed，低基数枚举） */
    public static final String REALTIME_EVENTS = "energy.realtime.events";
    /** 告警 Webhook 通知结果（result=success|failed；未配置 url 时不产生该指标） */
    public static final String NOTIFY_WEBHOOK = "energy.notify.webhook";

    private final MeterRegistry registry;

    /** MQTT 连接状态 Gauge 的底数（1=已连接，0=断开；引用须保持，防被 GC） */
    private final AtomicInteger mqttConnected = new AtomicInteger(0);
    /** 遥测缓冲积压 Gauge 的底数 */
    private final AtomicInteger telemetryBufferUsage = new AtomicInteger(0);
    /** SSE 实时推送连接数 Gauge 的底数 */
    private final AtomicInteger realtimeClients = new AtomicInteger(0);

    @PostConstruct
    void registerMeters() {
        // 从启动起暴露零值，Prometheus 才能识别第一次冲刷失败引起的增量。
        counter(TELEMETRY_FLUSH_FAILED, "遥测冲刷失败次数");
        Gauge.builder("energy.telemetry.buffer.usage", telemetryBufferUsage, AtomicInteger::get)
                .description("遥测批量缓冲当前积压条数")
                .register(registry);
    }

    /**
     * 注册 MQTT 连接状态 Gauge。仅由 mqtt.enabled=true 时装配的 MqttConnectivityMonitor 调用：
     * MQTT 有意关闭时不出现该指标，避免恒为 0 触发「断连」误告警。
     */
    public void registerMqttConnectedGauge() {
        Gauge.builder("energy.mqtt.connected", mqttConnected, AtomicInteger::get)
                .description("MQTT 入站订阅连接状态（1=已连接 0=断开）")
                .register(registry);
    }

    // ---------------------------------------------------------- 遥测链路
    public void telemetryReceived(String source) {
        Counter.builder(TELEMETRY_RECEIVED)
                .description("遥测上报帧数")
                .tag("source", source)
                .register(registry).increment();
    }

    public void telemetryDropped() {
        counter(TELEMETRY_DROPPED, "遥测队列满丢弃帧数").increment();
    }

    public void telemetryFlushFailed() {
        counter(TELEMETRY_FLUSH_FAILED, "遥测冲刷失败次数").increment();
    }

    public void telemetryFlushed(int rows, long costNanos) {
        counter(TELEMETRY_FLUSH_ROWS, "遥测批量落库行数").increment(rows);
        Timer.builder(TELEMETRY_FLUSH_DURATION)
                .description("遥测批量落库耗时")
                .register(registry).record(Duration.ofNanos(costNanos));
    }

    public void redisStateDegraded(String cause) {
        Counter.builder(TELEMETRY_REDIS_DEGRADED)
                .description("Redis 实时状态缓存降级次数")
                .tag("cause", cause)
                .register(registry).increment();
    }

    public void setBufferUsage(int usage) {
        telemetryBufferUsage.set(usage);
    }

    // ---------------------------------------------------------- 命令链路
    public void commandSent(String result) {
        Counter.builder(COMMAND_SENT)
                .description("命令下发结果")
                .tag("result", result)
                .register(registry).increment();
    }

    // ---------------------------------------------------------- 告警链路
    public void alertTriggered(String level) {
        Counter.builder(ALERT_TRIGGERED)
                .description("新告警触发")
                .tag("level", level == null ? "" : level)
                .register(registry).increment();
    }

    public void alertRecovered() {
        counter(ALERT_RECOVERED, "告警恢复次数").increment();
    }

    public void alertEvaluatedBatch(long costNanos) {
        Timer.builder(ALERT_EVALUATE_BATCH)
                .description("告警评估批次耗时")
                .register(registry).record(Duration.ofNanos(costNanos));
    }

    // ---------------------------------------------------------- 策略引擎
    public void strategyExecuted() {
        counter(STRATEGY_EXECUTED, "策略执行拍数").increment();
    }

    public void strategySkipped(String reason) {
        Counter.builder(STRATEGY_SKIPPED)
                .description("策略跳过次数")
                .tag("reason", reason)
                .register(registry).increment();
    }

    public void strategyAction(String action) {
        Counter.builder(STRATEGY_ACTION)
                .description("策略产出动作")
                .tag("action", action)
                .register(registry).increment();
    }

    public void strategyEvaluated() {
        counter(STRATEGY_EVALUATED, "策略离线评估落库次数").increment();
    }

    public void strategyEvalSkipped(String reason) {
        Counter.builder(STRATEGY_EVAL_SKIPPED)
                .description("策略离线评估跳过次数")
                .tag("reason", reason)
                .register(registry).increment();
    }

    // ---------------------------------------------------------- 计费链路
    /** 计费任务结果计数（result=success/failed）：失败是监控告警的一等输入（R07） */
    public void billingJob(String jobType, String result) {
        Counter.builder(BILLING_JOB)
                .description("计费任务执行结果")
                .tag("jobType", jobType == null ? "unknown" : jobType)
                .tag("result", result == null ? "unknown" : result)
                .register(registry).increment();
    }

    // ---------------------------------------------------------- MQTT
    public void mqttInboundReceived() {
        counter(MQTT_INBOUND_RECEIVED, "MQTT 入站遥测消息数").increment();
    }

    public void setMqttConnected(boolean connected) {
        mqttConnected.set(connected ? 1 : 0);
    }

    /** 进程内遥测总线死信数（消费失败入死信环时计数，运维侧积压/丢弃观测口） */
    public void telemetryBusDeadLettered() {
        counter(TELEMETRY_BUS_DEAD_LETTERED, "遥测总线死信数").increment();
    }

    // ---------------------------------------------------------- 实时推送（SSE）
    /** 由 RealtimePushService 启动时注册（连接数为 0 也注册，运维侧可见该指标存在） */
    public void registerRealtimeClientsGauge() {
        Gauge.builder(REALTIME_CLIENTS, realtimeClients, AtomicInteger::get)
                .description("SSE 实时推送当前连接数")
                .register(registry);
    }

    public void setRealtimeClients(int count) {
        realtimeClients.set(count);
    }

    public void realtimeEvent(String event) {
        Counter.builder(REALTIME_EVENTS)
                .description("实时推送事件数")
                .tag("event", event == null ? "" : event)
                .register(registry).increment();
    }

    public void notifyWebhook(String result) {
        Counter.builder(NOTIFY_WEBHOOK)
                .description("告警 Webhook 通知结果")
                .tag("result", result == null ? "" : result)
                .register(registry).increment();
    }

    /** 无 tag 计数的简写 */
    private Counter counter(String name, String description) {
        return Counter.builder(name).description(description).register(registry);
    }
}
