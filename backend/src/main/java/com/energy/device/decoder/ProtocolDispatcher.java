package com.energy.device.decoder;

import com.energy.common.exception.BusinessException;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 协议解码器分发器：Spring 注入所有 {@link ProtocolDecoder}，按 protocolCode 路由。
 */
@Component
public class ProtocolDispatcher {

    private final Map<String, ProtocolDecoder> decoders = new HashMap<>();

    /**
     * 构造时收集所有解码器。
     *
     * @param decoderList Spring 自动注入的解码器列表
     */
    public ProtocolDispatcher(List<ProtocolDecoder> decoderList) {
        for (ProtocolDecoder d : decoderList) {
            decoders.put(d.protocolCode(), d);
        }
    }

    /**
     * 按协议编码解码报文。
     *
     * @param protocol 协议编码
     * @param payload  原始报文
     * @return 解码结果
     */
    public TelemetryFrame dispatch(String protocol, byte[] payload) {
        ProtocolDecoder decoder = decoders.get(protocol);
        if (decoder == null) {
            throw new BusinessException("不支持的协议: " + protocol);
        }
        return decoder.decode(payload);
    }
}
