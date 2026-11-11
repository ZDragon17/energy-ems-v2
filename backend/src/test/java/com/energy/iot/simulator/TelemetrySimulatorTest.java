package com.energy.iot.simulator;

import com.energy.iot.protocol.DeviceContext;
import com.energy.iot.protocol.Iec104Codec;
import com.energy.device.decoder.TelemetryFrame;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 模拟器产物 → codec 解码的端到端闭环（覆盖生产代码路径，而非手写同构帧）。
 */
class TelemetrySimulatorTest {

    private final Iec104Codec codec = new Iec104Codec();

    @Test
    void simulatorFramesDecodeWithoutReplay() {
        for (int seq = 0; seq < 3; seq++) {
            byte[] frame = TelemetrySimulator.buildIec104Frame(seq, 25.5f, 30.0f);
            List<TelemetryFrame> frames = codec.decode(frame, DeviceContext.of("snSim", "iec104"));
            assertEquals(2, frames.size(), "seq=" + seq + " 不应被判重放");
            assertEquals("pvPower", frames.get(0).metric());
            assertEquals(BigDecimal.valueOf(25.5f), frames.get(0).value());
            assertEquals("temperature", frames.get(1).metric());
            assertEquals(BigDecimal.valueOf(30.0f), frames.get(1).value());
        }
    }

    @Test
    void simulatorSeqWrapStillDecodes() {
        byte[] last = TelemetrySimulator.buildIec104Frame(32767, 1.0f, 2.0f);
        byte[] wrapped = TelemetrySimulator.buildIec104Frame(0, 1.0f, 2.0f);
        assertEquals(2, codec.decode(last, DeviceContext.of("snWrapSim", "iec104")).size());
        assertEquals(2, codec.decode(wrapped, DeviceContext.of("snWrapSim", "iec104")).size());
    }
}
