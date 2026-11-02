package com.energy.iot.config;

import com.energy.iot.mqtt.TelemetryInboundHandler;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.integration.annotation.ServiceActivator;
import org.springframework.integration.channel.DirectChannel;
import org.springframework.integration.core.MessageProducer;
import org.springframework.integration.mqtt.core.DefaultMqttPahoClientFactory;
import org.springframework.integration.mqtt.core.MqttPahoClientFactory;
import org.springframework.integration.mqtt.inbound.MqttPahoMessageDrivenChannelAdapter;
import org.springframework.integration.mqtt.outbound.MqttPahoMessageHandler;
import org.springframework.integration.mqtt.support.DefaultPahoMessageConverter;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;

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
 * energy/{自己的sn}/telemetry、订阅 energy/{自己的sn}/command（broker 配置见 deploy/emqx/）。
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

    /** 订阅遥测 topic 通配符，+ 匹配设备 SN */
    @Value("${mqtt.topic.telemetry:energy/+/telemetry}")
    private String telemetryTopic;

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
     * 入站消息通道。
     *
     * @return DirectChannel
     */
    @Bean
    public MessageChannel mqttInputChannel() {
        return new DirectChannel();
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
        MqttPahoMessageDrivenChannelAdapter adapter =
                new MqttPahoMessageDrivenChannelAdapter(clientId + clientIdSuffix + "-sub", factory, telemetryTopic);
        adapter.setCompletionTimeout(5000);
        adapter.setConverter(new DefaultPahoMessageConverter());
        adapter.setQos(1);
        adapter.setOutputChannel(mqttInputChannel());
        return adapter;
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
}
