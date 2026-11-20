package com.energy.integration;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 双实例总线语义实证（v4.1 §3）：共享组"只发一次" vs 按实例组"各发一份"。
 *
 * <p>这两个语义是告警 webhook 不双发、而 SSE 能跨实例扇出的根据。本组用真实 broker
 * 验证 Kafka 分组行为，而不是停留在配置文本的断言上。</p>
 *
 * <p>需要本地 broker：设置环境变量 {@code HSCALE_KAFKA_BOOTSTRAP}（如 127.0.0.1:19092）。
 * 未设置或 broker 不可达时整类跳过——CI 无 broker 不应变红，但具备 broker 时必须实测。
 * 每个用例使用独立 topic，互不影响；用例结束后 topic 随类清理。</p>
 *
 * <p>范围声明：只证明 Kafka 消费组语义（同组分摊、异组各一份）。它不证明
 * 应用侧的 {@code @KafkaListener} 装配，后者由 {@code AlertEventConsumerGroupTest} 锁定注解契约。</p>
 */
class KafkaBrokerFanoutIT {

    private static final int PARTITIONS = 3;
    private static final int TOTAL = 12;

    private static String bootstrap;
    private static AdminClient admin;
    private static final List<String> createdTopics = new ArrayList<>();

    @BeforeAll
    static void requireBroker() {
        bootstrap = System.getenv("HSCALE_KAFKA_BOOTSTRAP");
        Assumptions.assumeTrue(bootstrap != null && !bootstrap.isBlank(),
                "需要本地 Kafka：设置 HSCALE_KAFKA_BOOTSTRAP");
        Assumptions.assumeTrue(reachable(bootstrap), "broker 不可达: " + bootstrap);
        Properties props = new Properties();
        props.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        admin = AdminClient.create(props);
    }

    @AfterAll
    static void cleanup() {
        if (admin != null) {
            // Windows 原生 Kafka 删除 topic 会因无法重命名/删除被映射的日志文件（KAFKA-1194）
            // 使整个 broker 以 "all log dirs have failed" 退出；测试结论已在此前得出，
            // 不能为清理而打挂开发者本机的 broker。topic 名带随机后缀，遗留不影响后续运行。
            boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
            if (!windows && !createdTopics.isEmpty()) {
                try {
                    admin.deleteTopics(createdTopics).all().get(15, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // 测试 topic 清理失败不阻断结论
                }
            }
            admin.close(Duration.ofSeconds(5));
        }
    }

    private static boolean reachable(String servers) {
        String first = servers.split(",")[0].trim();
        String host = first.startsWith("[") ? first.substring(1, first.indexOf(']')) : first.split(":")[0];
        int port = Integer.parseInt(first.substring(first.lastIndexOf(':') + 1));
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 2000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String newTopic() throws Exception {
        String topic = "it-fanout-" + UUID.randomUUID().toString().substring(0, 8);
        admin.createTopics(List.of(new NewTopic(topic, PARTITIONS, (short) 1))).all().get(15, TimeUnit.SECONDS);
        createdTopics.add(topic);
        return topic;
    }

    /** 已订阅 topic 的消费者；关闭自动提交，位移策略 earliest，保证确定性。 */
    private static KafkaConsumer<String, String> consumer(String group, String topic) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, group);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props);
        consumer.subscribe(List.of(topic));
        return consumer;
    }

    private static void publish(String topic, int count) throws Exception {
        Properties props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(props)) {
            for (int i = 0; i < count; i++) {
                producer.send(new ProducerRecord<>(topic, "key-" + i, "payload-" + i)).get(10, TimeUnit.SECONDS);
            }
            producer.flush();
        }
    }

    private static void pollInto(KafkaConsumer<String, String> consumer, List<String> sink, long millis) {
        for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(millis))) {
            sink.add(record.value());
        }
    }

    /**
     * 同组成员交替 poll 直到再平衡完成：每个成员都分到分区、分区互不重叠、并集覆盖全部分区。
     * 必须在发布消息之前完成，否则"谁拿到消息"取决于再平衡时序，测试就不确定了。
     */
    private static void awaitDisjointAssignment(KafkaConsumer<String, String> a, KafkaConsumer<String, String> b) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        Set<TopicPartition> as = Set.of();
        Set<TopicPartition> bs = Set.of();
        while (System.nanoTime() < deadline) {
            a.poll(Duration.ofMillis(200));
            b.poll(Duration.ofMillis(200));
            as = a.assignment();
            bs = b.assignment();
            Set<TopicPartition> union = new HashSet<>(as);
            union.addAll(bs);
            if (!as.isEmpty() && !bs.isEmpty() && union.size() == PARTITIONS
                    && as.size() + bs.size() == PARTITIONS) {
                return;
            }
        }
        fail("同组两个成员 60s 内未完成再平衡: a=" + as + " b=" + bs);
    }

    private static void awaitFullAssignment(KafkaConsumer<String, String> consumer) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < deadline) {
            consumer.poll(Duration.ofMillis(200));
            if (consumer.assignment().size() == PARTITIONS) {
                return;
            }
        }
        fail("消费者 60s 内未分到全部分区: " + consumer.assignment());
    }

    /** 共享组（webhook 语义）：两个成员同组 → 每条消息只被其中一个成员处理，不重复、不遗漏。 */
    @Test
    @Timeout(180)
    void sharedGroupDeliversEachMessageToExactlyOneMember() throws Exception {
        String topic = newTopic();
        String group = "it-webhook-shared-" + UUID.randomUUID().toString().substring(0, 8);
        List<String> fromA = new ArrayList<>();
        List<String> fromB = new ArrayList<>();
        try (KafkaConsumer<String, String> a = consumer(group, topic);
             KafkaConsumer<String, String> b = consumer(group, topic)) {
            awaitDisjointAssignment(a, b);
            publish(topic, TOTAL);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (fromA.size() + fromB.size() < TOTAL && System.nanoTime() < deadline) {
                pollInto(a, fromA, 200);
                pollInto(b, fromB, 200);
            }
            // 再观察一小段时间：若存在重复投递，多余记录会在这里出现
            for (int i = 0; i < 6; i++) {
                pollInto(a, fromA, 300);
                pollInto(b, fromB, 300);
            }
        }
        Set<String> seenA = new HashSet<>(fromA);
        Set<String> seenB = new HashSet<>(fromB);
        assertEquals(TOTAL, fromA.size() + fromB.size(), "共享组内消息总数应恰好等于发布数");
        assertTrue(Collections.disjoint(seenA, seenB), "同一条消息不得被两个成员同时处理");
        Set<String> union = new HashSet<>(seenA);
        union.addAll(seenB);
        assertEquals(TOTAL, union.size(), "共享组合并后应覆盖全部消息且无重复");
    }

    /** 按实例组（SSE 扇出语义）：两个成员不同组 → 每个成员各收全量一份。 */
    @Test
    @Timeout(180)
    void perInstanceGroupsEachReceiveTheirOwnCopy() throws Exception {
        String topic = newTopic();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        List<String> fromA = new ArrayList<>();
        List<String> fromB = new ArrayList<>();
        try (KafkaConsumer<String, String> a = consumer("it-sse-instance-a-" + suffix, topic);
             KafkaConsumer<String, String> b = consumer("it-sse-instance-b-" + suffix, topic)) {
            awaitFullAssignment(a);
            awaitFullAssignment(b);
            publish(topic, TOTAL);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while ((fromA.size() < TOTAL || fromB.size() < TOTAL) && System.nanoTime() < deadline) {
                pollInto(a, fromA, 200);
                pollInto(b, fromB, 200);
            }
            for (int i = 0; i < 6; i++) {
                pollInto(a, fromA, 300);
                pollInto(b, fromB, 300);
            }
        }
        assertEquals(TOTAL, fromA.size(), "实例 A 应恰好收到全量一份");
        assertEquals(TOTAL, fromB.size(), "实例 B 应恰好收到全量一份");
        assertEquals(new HashSet<>(fromA), new HashSet<>(fromB), "两个实例应收到同一批消息");
        assertEquals(TOTAL, new HashSet<>(fromA).size(), "单实例内不得有重复消息");
    }
}
