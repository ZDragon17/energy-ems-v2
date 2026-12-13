package com.energy.iot.config;

import com.energy.iot.mqtt.CommandAckInboundHandler;
import com.energy.iot.mqtt.TelemetryInboundHandler;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.channel.ExecutorChannel;
import org.springframework.integration.core.MessageProducer;
import org.springframework.integration.mqtt.core.DefaultMqttPahoClientFactory;
import org.springframework.integration.mqtt.core.MqttPahoClientFactory;
import org.springframework.integration.mqtt.inbound.MqttPahoMessageDrivenChannelAdapter;
import org.springframework.integration.mqtt.outbound.MqttPahoMessageHandler;
import org.springframework.integration.mqtt.support.DefaultPahoMessageConverter;
import org.springframework.integration.mqtt.support.MqttUtils;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * MQTT 接入配置。
 *
 * <p>通过 Spring Integration 连接 EMQX：</p>
 * <ul>
 *   <li>入站：订阅 {@code energy/+/telemetry}，把 JSON 遥测交给
 *       {@code com.energy.device.service.TelemetryService} 落库；</li>
 *   <li>出站：暴露 {@code mqttOutboundChannel}，由
 *       {@link com.energy.iot.mqtt.MqttOutboundGateway} 向 {@code energy/{sn}/command} 发布命令。</li>
 * </ul>
 *
 * <p>连接参数全部走配置中心，默认值保证本地无 EMQX 时可启动（自动重连）。</p>
 *
 * <p><b>设备鉴权边界（如实说明）</b>：本应用对 EMQX 是唯一订阅端——所有设备上行
 * 都经 broker 转发到这一条管理连接，入站消息只携带 topic 与 payload，
 * 拿不到发布该消息的设备连接身份（username/clientId 属于 broker 侧连接状态），
 * 因此应用层<b>无法</b>校验「topic 的 SN 与连接身份的绑定关系」，也不在此伪造校验。
 * 设备级鉴权由 broker 承担：设备以 device_api_key（DeviceApiKeyService 签发，
 * ak_ 前缀明文、库存哈希）作为凭据连接，EMQX HTTP 认证回调（/api/device-auth/emqx/authn）
 * 校验身份，授权回调（/api/device-auth/emqx/authz）限制每客户端只能发布
 * 自身 SN 的 telemetry 和 command/ack，以及订阅自身 SN 的 command（broker 配置见 deploy/emqx/）。
 * HTTP 直连上报链路则在 TelemetryService.report(req, plainKey) 处校验 API-Key。
 * 若未在 EMQX 配置 ACL，越权设备可伪造他机 SN 的遥测——该风险须在 broker 侧收口
 * （应用层不可达，TECH-DEBT 需留 MQTT 设备鉴权条目跟进）。</p>
 */
@Slf4j
@Configuration
@ConditionalOnProperty(name = "mqtt.enabled", havingValue = "true", matchIfMissing = false)
public class MqttConfig {

    /** EMQX 地址，例如 tcp://localhost:1883 */
    @Value("${mqtt.broker:tcp://localhost:1883}")
    private String broker;

    /** MQTT Client 前缀，实际订阅/发布会分别追加 -sub / -pub 后缀 */
    @Value("${mqtt.client-id:energy-admin}")
    private String clientId;

    /**
     * clientId 实例后缀：多实例部署时每实例配不同值（如 ${HOSTNAME}），
     * 否则同一前缀的两个实例会在 EMQX 上互踢导致重连风暴。
     * 单实例保持空串即与历史行为一致。
     */
    @Value("${mqtt.client-id-suffix:}")
    private String clientIdSuffix;

    /** 可选用户名 */
    @Value("${mqtt.username:}")
    private String username;

    /** 可选密码 */
    @Value("${mqtt.password:}")
    private String password;

    /**
     * 订阅遥测 topic 通配符，+ 匹配设备 SN。
     * {@code #} 兼容旧 3 段 topic 与真实 Modbus 网关的 4 段 topic
     * （第四段为 FC03 帧起始寄存器地址，见 DeviceContext.frameStart）。
     */
    @Value("${mqtt.topic.telemetry:energy/+/telemetry/#}")
    private String telemetryTopic;

    /**
     * MQTT 共享订阅组名。非空时使用 {@code $share/<group>/energy/+/telemetry}，
     * 由 EMQX 在组内分配上行消息。留空时使用普通订阅。
     */
    @Value("${mqtt.share-group:}")
    private String shareGroup;

    /**
     * 入站并发消费者线程数。压测实证：默认单消费者线程时，MQTT 入站
     * （解码 + Kafka 发布均同步阻塞）吞吐约 95 msg/s/实例，双实例合计 ~190 msg/s，
     * 成为写入路径瓶颈；放大并发后由 Kafka/时序库承接吞吐（两者余量远大于此）。
     * 多实例共享订阅下各实例独立消费，线程数按单实例 CPU 核数配置（2 核建议 4）。
     */
    @Value("${energy.mqtt.consumers:4}")
    private int consumers;

    /**
     * 构建 Paho 客户端工厂。
     *
     * @return MqttPahoClientFactory
     */
    @Bean
    public MqttPahoClientFactory mqttClientFactory() {
        DefaultMqttPahoClientFactory factory = new DefaultMqttPahoClientFactory();
        MqttConnectOptions options = new MqttConnectOptions();
        options.setServerURIs(new String[]{broker});
        options.setAutomaticReconnect(true);
        options.setCleanSession(true);
        options.setKeepAliveInterval(30);
        if (username != null && !username.isBlank()) {
            options.setUserName(username);
            options.setPassword(password == null ? new char[0] : password.toCharArray());
        }
        factory.setConnectionOptions(options);
        log.info("MQTT client factory initialized, broker={}, clientId={}, topic={}",
                broker, clientId, telemetryTopic);
        return factory;
    }

    /**
     * 入站消息通道：ExecutorChannel + 线程池并行处理。
     *
     * <p>压测实证：DirectChannel 同步串行时，MQTT 入站（解码 + Kafka 发布均同步阻塞）
     * 吞吐约 95 msg/s/实例，双实例合计 ~190 msg/s，成为写入路径瓶颈；
     * 改异步线程池后，接收与处理解耦、处理并行，吞吐由 Kafka/时序库承接（余量远大于此）。
     * 支持 QoS 1 手动确认，帧间无强序要求。线程数按单实例 CPU 核数配置（2 核建议 4）。</p>
     *
     * @return ExecutorChannel
     */
    @Bean
    public MessageChannel mqttInputChannel() {
        return new ExecutorChannel(mqttInboundExecutor());
    }

    /** 入站处理线程池：core=consumers，queue 缓冲防突发丢帧 */
    @Bean
    public TaskExecutor mqttInboundExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(consumers);
        executor.setMaxPoolSize(consumers * 2);
        executor.setQueueCapacity(20000);
        executor.setThreadNamePrefix("mqtt-in-");
        // 饱和时由接收线程处理，反压到 MQTT 接收端。手动 ACK 在处理完该报文后才发送。
        executor.setRejectedExecutionHandler(new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }

    /**
     * 出站消息通道。
     *
     * @return DirectChannel
     */
    @Bean
    public MessageChannel mqttOutboundChannel() {
        return new DirectChannel();
    }

    /**
     * 入站适配器：订阅遥测 topic，把消息投递到 {@link #mqttInputChannel()}。
     *
     * @param factory Paho 客户端工厂
     * @return MessageProducer
     */
    @Bean
    public MessageProducer mqttInbound(MqttPahoClientFactory factory) {
        String topic = subscriptionTopic();
        MqttConnectOptions sharedOptions = factory.getConnectionOptions();
        MqttConnectOptions telemetryOptions = MqttUtils.cloneConnectOptions(sharedOptions);
        // Spring Integration's clone helper intentionally omits serverURIs.
        telemetryOptions.setServerURIs(sharedOptions.getServerURIs().clone());
        telemetryOptions.setCleanSession(false);
        DefaultMqttPahoClientFactory telemetryFactory = new DefaultMqttPahoClientFactory();
        telemetryFactory.setConnectionOptions(telemetryOptions);
        MqttPahoMessageDrivenChannelAdapter adapter = new MqttPahoMessageDrivenChannelAdapter(
                clientId + clientIdSuffix + "-sub", telemetryFactory, topic);
        adapter.setManualAcks(true);
        adapter.setCompletionTimeout(5000);
        // payload 保留 byte[]：JSON 遥测与 Modbus RTU 等二进制帧都必须原样交给协议编解码器，
        // 默认 String 转换会把含 ≥0x80 字节的二进制帧按 UTF-8 有损解码为 U+FFFD，导致 CRC 校验失败
        DefaultPahoMessageConverter converter = new DefaultPahoMessageConverter();
        converter.setPayloadAsBytes(true);
        adapter.setConverter(converter);
        adapter.setQos(1);
        adapter.setOutputChannel(mqttInputChannel());
        return adapter;
    }

    String subscriptionTopic() {
        if (shareGroup == null || shareGroup.isBlank()) {
            return telemetryTopic;
        }
        if (!shareGroup.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("mqtt.share-group 只允许字母、数字、下划线和连字符");
        }
        if (clientIdSuffix == null || clientIdSuffix.isBlank()) {
            throw new IllegalArgumentException("MQTT 共享订阅要求每实例配置唯一的 MQTT_CLIENT_ID_SUFFIX");
        }
        return "$share/" + shareGroup + "/" + telemetryTopic;
    }

    /**
     * 出站处理器：把发到 {@code mqttOutboundChannel} 的消息 publish 到 MQTT。
     *
     * @param factory Paho 客户端工厂
     * @return MessageHandler
     */
    @Bean
    @ServiceActivator(inputChannel = "mqttOutboundChannel")
    public MessageHandler mqttOutbound(MqttPahoClientFactory factory) {
        MqttPahoMessageHandler handler = new MqttPahoMessageHandler(clientId + clientIdSuffix + "-pub", factory);
        handler.setAsync(true);
        handler.setDefaultQos(1);
        handler.setDefaultRetained(false);
        handler.setCompletionTimeout(5000);
        return handler;
    }

    /**
     * 把遥测入站处理器绑定到 {@code mqttInputChannel}。
     *
     * @param handler 由组件扫描注册的处理器
     * @return 同一个 handler 实例（供 ServiceActivator 识别）
     */
    @Bean
    @ServiceActivator(inputChannel = "mqttInputChannel")
    public MessageHandler telemetryInboundActivator(TelemetryInboundHandler handler) {
        return handler;
    }

    /**
     * 命令回执入站适配器（W3 补线）：订阅 {@code energy/+/command/ack}，投递到
     * {@code mqttAckInputChannel}（同步 DirectChannel——回执量级远低于遥测，
     * 不需要 ExecutorChannel 缓冲）。
     *
     * <p>补线原因：CommandAckInboundHandler 自 V60 就绪，但其 javadoc 所指的
     * {@code mqttAckInbound} 订阅从未在 MqttConfig 落地——处理器无订阅者，
     * 真实 broker 的 ack 到达后无人消费。命令链一直只靠超时扫描终态。</p>
     *
     * <p>设置 {@code mqtt.command-ack-enabled=true} 后建立回执订阅。启用前确认 broker
     * 允许平台连接订阅 {@code energy/+/command/ack}，并将设备的发布权限限定到自身 SN。</p>
     *
     * <p>共享订阅：ack 属管理面低流量 topic，多实例同时订阅会各收一份重复处理；
     * 无共享订阅时按普通通配订阅，多实例由 {@code CommandAckInboundHandler}
     * → DeviceCommandService 的 requestId 条件终态更新天然幂等收敛。</p>
     */
    @Bean
    public MessageChannel mqttAckInputChannel() {
        return new DirectChannel();
    }

    /**
     * 命令回执入站适配器：独立 Paho 客户端（-ack 后缀），与遥测订阅互不影响。
     */
    @Bean
    @ConditionalOnProperty(name = "mqtt.command-ack-enabled", havingValue = "true")
    public MessageProducer mqttAckInbound(MqttPahoClientFactory factory) {
        MqttPahoMessageDrivenChannelAdapter adapter =
                new MqttPahoMessageDrivenChannelAdapter(clientId + clientIdSuffix + "-ack", factory,
                        "energy/+/command/ack");
        adapter.setCompletionTimeout(5000);
        DefaultPahoMessageConverter converter = new DefaultPahoMessageConverter();
        converter.setPayloadAsBytes(true);
        adapter.setConverter(converter);
        adapter.setQos(1);
        adapter.setOutputChannel(mqttAckInputChannel());
        return adapter;
    }

    /**
     * 把命令回执处理器绑定到 {@code mqttAckInputChannel}。
     */
    @Bean
    @ServiceActivator(inputChannel = "mqttAckInputChannel")
    public MessageHandler commandAckInboundActivator(CommandAckInboundHandler handler) {
        return handler;
    }
}
