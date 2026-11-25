package com.energy.ocpp.config;

import com.energy.ocpp.OcppHandshakeInterceptor;
import com.energy.ocpp.OcppWebSocketEndpoint;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.support.DefaultHandshakeHandler;

import java.util.List;

/**
 * OCPP WebSocket 端点注册：仅暴露 {@code /ocpp/{chargePointId}}。
 *
 * <p>服务端只协商 {@code energy.ocpp.subprotocol}（默认 ocpp2.0.1），
 * 子协议列表中的 ak_ 密钥项不会被回显。</p>
 */
@Configuration
@EnableWebSocket
@EnableConfigurationProperties(OcppProperties.class)
@RequiredArgsConstructor
public class OcppWebSocketConfig implements WebSocketConfigurer {

    private final OcppProperties properties;
    private final OcppHandshakeInterceptor handshakeInterceptor;
    private final OcppWebSocketEndpoint endpoint;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        DefaultHandshakeHandler handshakeHandler = new DefaultHandshakeHandler();
        // 真实 API 是 varargs，用 List.toArray 保持"单一子协议"约束
        handshakeHandler.setSupportedProtocols(List.of(properties.getSubprotocol()).toArray(new String[0]));
        registry.addHandler(endpoint, "/ocpp/{chargePointId}")
                .setHandshakeHandler(handshakeHandler)
                .addInterceptors(handshakeInterceptor)
                // OCPP 桩是非浏览器客户端，无 Origin 头；有 Origin 时不限制来源
                .setAllowedOriginPatterns("*");
    }
}
