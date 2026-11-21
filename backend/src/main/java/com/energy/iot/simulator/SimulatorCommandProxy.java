package com.energy.iot.simulator;

import com.energy.device.dto.CommandAck;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 模拟器命令代理（W3）：独立 Paho 客户端替模拟设备订阅 {@code energy/{sn}/command}，
 * 收到命令后经 {@link CommandResponder} 产 ack 回发 {@code energy/{sn}/command/ack}。
 *
 * <p><b>双开关</b>（门④major：两个条件都必须在代码层生效，不能只靠文档）：
 * {@code energy.simulator.respond-commands=true} 且 {@code energy.simulator.mqtt-publish=true}
 * 同时开启才生效——命令只有经真实 broker 管道下发才会到达本代理。仅凭第一个开关
 * （respond-commands）在模拟器直报模式下开启时，本代理启动即 WARN 并不连接。</p>
 *
 * <p>在隔离联调 broker 上使用专用模拟 SN。本代理按配置中的 SN 收发命令和应答，
 * {@code prod} profile 禁用。采用 EMQX 设备凭据时，每个连接只能代表一个 SN。</p>
 *
 * <p>替换真设备协议对接时实现 {@link CommandResponder} 即可（@Component 覆盖或
 * @Primary），订阅/发布/重连 plumbing 不变。</p>
 */
@Slf4j
@Component
@Profile("!prod")
@ConditionalOnProperty(name = "energy.simulator.respond-commands", havingValue = "true")
public class SimulatorCommandProxy implements SmartLifecycle {

    private final String broker;
    private final String username;
    private final String password;
    private final List<String> sns;
    private final boolean mqttPublish;
    private final CommandResponder responder;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private volatile boolean running;
    private volatile MqttClient client;
    /**
     * 门④R2 major：Paho 回调线程（CommsCallback）里同步调 client.publish/subscribe 会自死锁
     * ——QoS1 的完成通知也要走同一条回调线程。所有来自回调线程的 MQTT 操作都转投本线程。
     */
    private final java.util.concurrent.ExecutorService callbackExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "sim-command-proxy-callback");
                t.setDaemon(true);
                return t;
            });

    public SimulatorCommandProxy(@Value("${mqtt.broker:tcp://localhost:1883}") String broker,
                                 @Value("${mqtt.username:}") String username,
                                 @Value("${mqtt.password:}") String password,
                                 @Value("${energy.simulator.command-proxy-sns:}") List<String> sns,
                                 @Value("${energy.simulator.mqtt-publish:false}") boolean mqttPublish,
                                 CommandResponder responder) {
        this.broker = broker;
        this.username = username;
        this.password = password;
        this.sns = sns == null ? List.of()
                : sns.stream().map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        if (this.sns.stream().anyMatch(sn -> sn.indexOf('/') >= 0 || sn.indexOf('+') >= 0
                || sn.indexOf('#') >= 0 || sn.indexOf('\0') >= 0)) {
            throw new IllegalArgumentException("命令应答代理要求配置明确的设备 SN");
        }
        this.mqttPublish = mqttPublish;
        this.responder = responder;
    }

    @Override
    public void start() {
        running = true;
        if (sns.isEmpty()) {
            log.warn("event=simulator.command.proxy.empty-sns note=energy.simulator.respond-commands 开启但未配 command-proxy-sns，代理不连接");
            return;
        }
        if (!mqttPublish) {
            // 双开关第二道（门④major）：直报模式下命令不经过 broker，代理无命令可应，
            // 开着只会误联 broker——拒绝连接并明示。
            log.warn("event=simulator.command.proxy.inactive note=respond-commands 开启但 energy.simulator.mqtt-publish=false（命令不经 broker，代理不连接）");
            return;
        }
        log.warn("event=simulator.command.proxy.active note=模拟器命令代理已启用（仅限本地/联调 broker；生产 ACL 放行时会替真实设备回 ack，生产不得开启）");
        try {
            client = new MqttClient(broker, "sim-command-proxy-" + Long.toHexString(System.nanoTime()),
                    new MemoryPersistence());
            client.setTimeToWait(5000);
            MqttConnectOptions options = new MqttConnectOptions();
            options.setAutomaticReconnect(true);
            options.setCleanSession(true);
            options.setConnectionTimeout(10);
            if (username != null && !username.isBlank()) {
                options.setUserName(username);
                options.setPassword(password == null ? new char[0] : password.toCharArray());
            }
            // automaticReconnect 后订阅会丢失：connectComplete 里重订阅（cleanSession=true）
            client.setCallback(new org.eclipse.paho.client.mqttv3.MqttCallbackExtended() {
                @Override
                public void connectComplete(boolean reconnect, String serverURI) {
                    if (reconnect && running) {
                        // Paho 的回调线程需要继续接收订阅确认，因此在工作线程重新订阅。
                        callbackExecutor.execute(() -> sns.forEach(SimulatorCommandProxy.this::subscribe));
                    }
                }

                @Override
                public void connectionLost(Throwable cause) {
                    log.warn("event=simulator.command.proxy.connection.lost cause={}",
                            cause == null ? "unknown" : cause.getClass().getSimpleName());
                }

                @Override
                public void messageArrived(String topic, MqttMessage message) { /* 经 subscribe 回调处理 */ }

                @Override
                public void deliveryComplete(org.eclipse.paho.client.mqttv3.IMqttDeliveryToken token) { /* QoS1 由客户端确认 */ }
            });
            client.connect(options);
            sns.forEach(this::subscribe);
            log.info("event=simulator.command.proxy.started broker={} sns={}", broker, sns.size());
        } catch (Exception e) {
            log.error("event=simulator.command.proxy.start.failed broker={} cause={}",
                    broker, e.getClass().getSimpleName(), e);
        }
    }

    private void subscribe(String sn) {
        try {
            client.subscribe("energy/" + sn + "/command", 1, (topic, message) -> onCommand(sn, message));
        } catch (Exception e) {
            log.error("event=simulator.command.proxy.subscribe.failed sn={} cause={}",
                    sn, e.getClass().getSimpleName());
        }
    }

    private void onCommand(String sn, MqttMessage message) {
        byte[] payload = message.getPayload();
        CommandAck ack = responder.handle(payload);
        if (ack == null) {
            log.debug("event=simulator.command.proxy.unrecognized sn={} bytes={}", sn, payload.length);
            return;
        }
        // 回调线程不得同步 publish（门④R2）：QoS1 PUBACK 等待会死锁 CommsCallback 线程。
        callbackExecutor.execute(() -> {
            try {
                byte[] ackJson = objectMapper.writeValueAsBytes(ack);
                MqttMessage out = new MqttMessage(ackJson);
                out.setQos(1);
                client.publish("energy/" + sn + "/command/ack", out);
                log.info("event=simulator.command.proxy.acked sn={} requestId={}", sn, ack.requestId());
            } catch (Exception e) {
                log.error("event=simulator.command.proxy.ack.failed sn={} cause={}",
                        sn, e.getClass().getSimpleName());
            }
        });
    }

    @Override
    public void stop() {
        running = false;
        callbackExecutor.shutdown();
        try {
            if (client != null) {
                if (client.isConnected()) {
                    client.disconnect();
                }
                client.close();
            }
        } catch (Exception e) {
            log.debug("event=simulator.command.proxy.stop.failed cause={}", e.getClass().getSimpleName());
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
