package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.dto.CommandFrame;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * IEC 60870-5-104 最小适配器（M2.1 SPI）：遥测上行解码 + 遥控下行编码。
 *
 * <p><b>最小子集边界（可运行可验收，非完整站规）</b>：
 * <ul>
 *   <li>APDU 帧头校验：0x68 启动符 + 长度字节 + 总长自洽（{@code payload.length == len + 2}）</li>
 *   <li>遥测：ASDU 类型 13（M_ME_NC 带时标短浮点）——IEC 104 最常用的遥测类型，
 *       信息对象地址 1=pvPower(kW)、2=temperature(℃)，与模拟器编码约定一致</li>
 *   <li>下行：C_SC_NA（类型 45 单点遥控）最小命令帧（IOA=1 启停）</li>
 * </ul>
 * 未实现：U/S 帧握手、发送/接收序号滑动窗口、CP56Time2a 时标解析、遥控/遥信全集。
 * 帧经 MQTT 承载（energy/{sn}/telemetry 二进制 payload），与 Modbus RTU 同路。</p>
 */
@Slf4j
@Component
public class Iec104Codec implements ProtocolCodec {

    /** APDU 启动符 */
    private static final int START = 0x68;
    /** M_ME_NC 带时标短浮点遥测 */
    private static final int TYPE_M_ME_NC = 13;
    /** C_SC_NA 单点遥控 */
    private static final int TYPE_C_SC_NA = 45;
    /** 信息对象地址 → 指标名（模拟器编码约定） */
    private static final int IOA_POWER = 1;
    private static final int IOA_TEMP = 2;
    /** 单信息对象长度：IOA 3B + float 4B + CP56Time2a 7B */
    private static final int OBJECT_LEN = 14;
    /** ASDU 头长度：类型 + VSQ + COT 2B + 公共地址 2B */
    private static final int ASDU_HEAD = 6;

    @Override
    public String protocolCode() {
        return "iec104";
    }

    @Override
    public boolean validate(byte[] payload) {
        if (payload == null || payload.length < 6) {
            return false;
        }
        if ((payload[0] & 0xFF) != START) {
            return false;
        }
        int len = payload[1] & 0xFF;
        // 总长 = 1(0x68) + 1(len) + len(控制域4 + ASDU)
        return payload.length == len + 2;
    }

    @Override
    public List<TelemetryFrame> decode(byte[] payload, DeviceContext ctx) {
        if (!validate(payload)) {
            throw new BusinessException("iec104 报文不合法");
        }
        int len = payload[1] & 0xFF;
        if (len < ASDU_HEAD + ASDU_HEAD) {
            return List.of();
        }
        int asduStart = 6; // 0x68 + len + 控制域 4B
        int type = payload[asduStart] & 0xFF;
        if (type != TYPE_M_ME_NC) {
            // 最小子集：非 M_ME_NC 遥测帧忽略（如遥控确认/其他类型遥测）
            return List.of();
        }
        int vsq = payload[asduStart + 1] & 0xFF;
        int count = vsq & 0x7F;
        if ((vsq & 0x80) != 0) {
            // 最小子集：仅支持 SQ=0（非连续寻址，每对象自带 IOA）；SQ=1 连续寻址不支持
            return List.of();
        }
        if (count <= 0 || count > 16) {
            return List.of();
        }
        int ioStart = asduStart + ASDU_HEAD;
        if (ioStart + (long) count * OBJECT_LEN > payload.length) {
            return List.of();
        }
        List<TelemetryFrame> frames = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int off = ioStart + i * OBJECT_LEN;
            // IOA 3B LSB 在前（IEC 104 标准字节序）
            int ioa = (payload[off] & 0xFF)
                    | ((payload[off + 1] & 0xFF) << 8)
                    | ((payload[off + 2] & 0xFF) << 16);
            // float 4B 大端（最高有效字节在前）
            int bits = ((payload[off + 3] & 0xFF) << 24)
                    | ((payload[off + 4] & 0xFF) << 16)
                    | ((payload[off + 5] & 0xFF) << 8)
                    | (payload[off + 6] & 0xFF);
            String metric = switch (ioa) {
                case IOA_POWER -> "pvPower";
                case IOA_TEMP -> "temperature";
                default -> null;
            };
            if (metric != null) {
                frames.add(new TelemetryFrame(ctx.sn(), metric,
                        BigDecimal.valueOf(Float.intBitsToFloat(bits)), LocalDateTime.now()));
            }
        }
        return frames;
    }

    @Override
    public byte[] encode(CommandFrame cmd) {
        // C_SC_NA 最小遥控帧：0x68 len 控制域4B + [45][VSQ=1][COT 激活 06 00][公共地址 01 00][IOA 01 00 00][SCO]
        boolean on = cmd.params() != null && Boolean.TRUE.equals(cmd.params().get("on"));
        byte[] asdu = new byte[ASDU_HEAD + 4];
        asdu[0] = (byte) TYPE_C_SC_NA;
        asdu[1] = 0x01;
        asdu[2] = 0x06;
        asdu[3] = 0x00;
        asdu[4] = 0x01;
        asdu[5] = 0x00;
        asdu[6] = 0x01; // IOA=1（控制目标：逆变器启停）
        asdu[7] = 0x00;
        asdu[8] = 0x00;
        asdu[9] = (byte) (on ? 0x01 : 0x00); // SCO: 单点命令 ON/OFF
        byte[] apdu = new byte[6 + asdu.length];
        apdu[0] = (byte) START;
        apdu[1] = (byte) (4 + asdu.length);
        apdu[2] = 0x04; // I 帧发送序号 1（演示固定，不做滑动窗口）
        apdu[3] = 0x00;
        apdu[4] = 0x00;
        apdu[5] = 0x00;
        System.arraycopy(asdu, 0, apdu, 6, asdu.length);
        return apdu;
    }
}
