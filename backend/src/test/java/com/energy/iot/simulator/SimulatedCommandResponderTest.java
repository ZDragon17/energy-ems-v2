package com.energy.iot.simulator;

import com.energy.device.dto.CommandAck;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * W3 模拟命令应答器：requestId 回显契约（CommandAckInboundHandler 按
 * requestId 定位日志行，错误回显会让真 ack 落到未知 requestId 被丢弃）。
 */
class SimulatedCommandResponderTest {

    private final SimulatedCommandResponder responder = new SimulatedCommandResponder();

    @Test
    void echoesRequestIdWithSuccess() {
        byte[] payload = "{\"functionCode\":\"setRelay\",\"params\":\"{\\\"on\\\":true}\",\"requestId\":\"abc123def4567890\"}"
                .getBytes(StandardCharsets.UTF_8);
        CommandAck ack = responder.handle(payload);
        assertNotNull(ack);
        assertEquals("abc123def4567890", ack.requestId());
        assertEquals("success", ack.status());
    }

    @Test
    void returnsNullForMissingRequestId() {
        byte[] payload = "{\"functionCode\":\"setRelay\",\"params\":\"{}\"}".getBytes(StandardCharsets.UTF_8);
        assertNull(responder.handle(payload), "缺 requestId 不可回 ack（对端按超时终态）");
    }

    @Test
    void returnsNullForNonJsonBinary() {
        // Modbus 二进制命令帧（非 JSON）：模拟应答器不认，返回 null
        byte[] frame = new byte[]{0x01, 0x06, 0x00, 0x0A, (byte) 0xFF, 0x00, 0x4B, (byte) 0x1D};
        assertNull(responder.handle(frame));
    }

    @Test
    void returnsNullForEmptyPayload() {
        assertNull(responder.handle(new byte[0]));
        assertNull(responder.handle(null));
    }
}
