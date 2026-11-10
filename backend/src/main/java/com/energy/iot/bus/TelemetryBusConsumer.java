package com.energy.iot.bus;

import com.energy.common.observability.BusinessMetrics;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.service.TelemetryService;
import com.energy.iot.protocol.DeviceContext;
import com.energy.iot.protocol.ProtocolCodec;
import com.energy.iot.protocol.ProtocolRegistry;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 遥测总线消费者：消费 {@code energy.telemetry.raw}，复用 MQTT JSON 协议编解码
 * 后经 {@link TelemetryService#report} 落库，触发告警链评估与 SSE 推送。
 *
 * <p>消费端与 HTTP/MQTT 接入共用同一 report 管道（TelemetryBuffer 批量落库、
 * 在线状态刷新、告警链），保证「直连」与「总线」两条路径业务语义完全一致。</p>
 *
 * <p>失败语义（走查 K-2）：消费位移由容器自动提交，失败消息不会被 broker 重投；
 * 因此解析失败整条跳过、单帧落库失败只跳过该帧并继续后续帧。异常统一记 error
 * （含 Kafka key、payload 摘要与长度）并写入有界内存死信缓冲（最近
 * {@value #DEAD_LETTER_CAPACITY} 条，同时计 {@code energy.telemetry.bus.deadletter}），
 * 供排查与告警。不引入 {@code *.DLT} topic：需同步新增 topic / compose 配置与
 * 消费端错误处理器，超出本次最小修复范围。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "energy.bus.enabled", havingValue = "true", matchIfMissing = false)
public class TelemetryBusConsumer {

    private final TelemetryService telemetryService;
    private final ProtocolRegistry protocolRegistry;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 内存死信缓冲上限：只保留最近 N 条（payload 仅存摘要，不驻留原始报文） */
    static final int DEAD_LETTER_CAPACITY = 200;

    private final BusinessMetrics metrics;
    /** 最近消费失败记录（有界，满则丢最旧） */
    private final Deque<DeadLetter> deadLetters = new ArrayDeque<>(DEAD_LETTER_CAPACITY);
    private final AtomicLong deadLetterTotal = new AtomicLong();

    @KafkaListener(topics = "${energy.bus.topic-telemetry:energy.telemetry.raw}",
            groupId = "${energy.bus.group:energy-admin}")
    public void onTelemetry(String payload, @Header(org.springframework.kafka.support.KafkaHeaders.RECEIVED_KEY) String key) {
        if (payload == null || payload.isBlank()) {
            return;
        }
        List<TelemetryFrame> frames;
        try {
            frames = decode(payload, key == null ? "" : key);
        } catch (Exception e) {
            recordDeadLetter(key, payload, "decode-failed", e);
            return;
        }
        for (TelemetryFrame frame : frames) {
            try {
                telemetryService.report(toRequest(frame));
            } catch (Exception e) {
                // 单帧脏数据（未注册 SN / 非法指标）只跳过该帧，后续帧继续，避免整条消息丢弃
                recordDeadLetter(key, payload,
                        "report-failed sn=" + frame.sn() + " metric=" + frame.metric(), e);
            }
        }
    }

    /** 单帧或数组统一解析；复用 MQTT JSON 语义（缺 sn/metric/value 的帧跳过） */
    private List<TelemetryFrame> decode(String payload, String keySn) throws Exception {
        String head = payload.substring(0, 1).trim();
        List<Map<String, Object>> nodes;
        if ("[".equals(head)) {
            nodes = objectMapper.readValue(payload, new TypeReference<List<Map<String, Object>>>() {
            });
        } else {
            Map<String, Object> node = objectMapper.readValue(payload,
                    new TypeReference<Map<String, Object>>() {
                    });
            nodes = List.of(node);
        }
        List<TelemetryFrame> frames = new ArrayList<>();
        for (Map<String, Object> node : nodes) {
            String sn = str(node.get("sn"));
            String metric = str(node.get("metric"));
            Object rawValue = node.get("value");
            if (sn == null || sn.isEmpty() || metric == null || metric.isEmpty() || rawValue == null) {
                log.warn("telemetry bus frame missing fields, skip: {}", node);
                continue;
            }
            frames.add(new TelemetryFrame(sn, metric, new BigDecimal(String.valueOf(rawValue)),
                    parseTs(node.get("ts"))));
        }
        return frames;
    }

    private LocalDateTime parseTs(Object raw) {
        if (raw == null) {
            return LocalDateTime.now();
        }
        try {
            long epoch = ((Number) raw).longValue();
            Instant instant = epoch > 100_000_000_000L
                    ? Instant.ofEpochMilli(epoch) : Instant.ofEpochSecond(epoch);
            return LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
        } catch (Exception e) {
            return LocalDateTime.now();
        }
    }

    private TelemetryReportRequest toRequest(TelemetryFrame frame) {
        TelemetryReportRequest req = new TelemetryReportRequest();
        req.setSn(frame.sn());
        req.setMetric(frame.metric());
        req.setValue(frame.value());
        if (frame.ts() != null) {
            req.setTs(frame.ts().toString());
        }
        return req;
    }

    private String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    /**
     * 记录一条消费死信：error 日志（含 key / payload 摘要）+ 有界内存保留 + 计数。
     *
     * @param key     Kafka 消息 key（设备 SN）
     * @param payload 原始报文（只取摘要，不驻留）
     * @param reason  失败原因
     * @param e       异常
     */
    private void recordDeadLetter(String key, String payload, String reason, Exception e) {
        String digest = digest(payload);
        long total = deadLetterTotal.incrementAndGet();
        synchronized (deadLetters) {
            if (deadLetters.size() >= DEAD_LETTER_CAPACITY) {
                deadLetters.removeFirst();
            }
            deadLetters.addLast(new DeadLetter(Instant.now(), key, digest,
                    reason + ": " + e.getClass().getSimpleName()));
        }
        metrics.telemetryBusDeadLettered();
        log.error("telemetry bus dead letter, key={}, digest={}, payloadLen={}, reason={}, total={}",
                key, digest, payload.length(), reason, total, e);
    }

    /** payload 摘要：SHA-256 前 8 字节十六进制（关联日志与原始文件，不落原文） */
    private static String digest(String payload) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 8);
        } catch (Exception e) {
            return "n/a";
        }
    }

    /** 已记录死信总数（监控/测试用） */
    long deadLetterTotal() {
        return deadLetterTotal.get();
    }

    /** 最近死信快照（旧→新，排查/测试用） */
    List<DeadLetter> recentDeadLetters() {
        synchronized (deadLetters) {
            return List.copyOf(deadLetters);
        }
    }

    /**
     * 一条消费死信。
     *
     * @param at      记录时间
     * @param key     Kafka 消息 key
     * @param digest  payload 摘要
     * @param reason  失败原因（含异常类型）
     */
    record DeadLetter(Instant at, String key, String digest, String reason) {
    }
}
