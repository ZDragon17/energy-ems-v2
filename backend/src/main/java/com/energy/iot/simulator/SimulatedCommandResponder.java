package com.energy.iot.simulator;

import com.energy.device.dto.CommandAck;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * 默认应答器：JSON 命令解析 requestId 后一律回 success。
 *
 * <p>模拟联调用——验证「下发→设备侧→ack→日志终态」全链管道，不模拟真实
 * 设备语义（部分成功/协议错误）。payload 非 JSON 或缺 requestId 返回 null
 * （与真设备不可识别命令的行为一致：不回 ack，平台按超时终态）。</p>
 */
@Slf4j
@Component
public class SimulatedCommandResponder implements CommandResponder {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public CommandAck handle(byte[] payload) {
        if (payload == null || payload.length == 0) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(new String(payload, StandardCharsets.UTF_8));
            String requestId = node.path("requestId").asText(null);
            if (requestId == null || requestId.isBlank()) {
                return null;
            }
            return new CommandAck(requestId, "success", null, "simulated", null);
        } catch (Exception e) {
            log.debug("simulated responder: payload not JSON, len={}", payload.length);
            return null;
        }
    }
}
