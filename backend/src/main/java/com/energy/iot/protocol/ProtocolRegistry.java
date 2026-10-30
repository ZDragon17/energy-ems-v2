package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 协议注册中心（M2.1）：启动时收集所有 {@link ProtocolCodec} Bean，
 * 按 protocolCode 路由。新协议实现 + @Component 即接入，零配置。
 *
 * <p>重复 protocolCode 是部署级错误（两个 Bean 声明同码），启动即失败
 * 而不是运行时静默覆盖——静默覆盖会让「接的哪个实现」变成玄学。</p>
 */
@Component
public class ProtocolRegistry {

    private static final Logger log = LoggerFactory.getLogger(ProtocolRegistry.class);

    private final Map<String, ProtocolCodec> codecs = new ConcurrentHashMap<>();

    /**
     * 构造时收集所有编解码器，重复 protocolCode 直接失败。
     *
     * @param codecList Spring 自动注入的编解码器列表
     */
    public ProtocolRegistry(List<ProtocolCodec> codecList) {
        for (ProtocolCodec codec : codecList) {
            String code = codec.protocolCode();
            ProtocolCodec prev = codecs.put(code, codec);
            if (prev != null) {
                throw new IllegalStateException("协议编码重复注册: " + code
                        + " -> " + prev.getClass().getName() + " / " + codec.getClass().getName());
            }
        }
        log.info("ProtocolRegistry initialized: {} codecs {}", codecs.size(), codecs.keySet());
    }

    /**
     * 按协议编码取编解码器。
     *
     * @param protocol 协议编码
     * @return 编解码器
     */
    public Optional<ProtocolCodec> find(String protocol) {
        return Optional.ofNullable(codecs.get(protocol));
    }

    /**
     * 按协议编码取编解码器，未注册则抛业务异常。
     *
     * @param protocol 协议编码
     * @return 编解码器
     * @throws BusinessException 协议未注册
     */
    public ProtocolCodec mustGet(String protocol) {
        return find(protocol).orElseThrow(() -> new BusinessException("不支持的协议: " + protocol));
    }

    /**
     * 已注册协议数（监控/测试用）。
     *
     * @return 数量
     */
    public int size() {
        return codecs.size();
    }
}
