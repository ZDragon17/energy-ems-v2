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
                .addInterceptors(handshakeInterceptor);
        // 复审 3.3：收紧来源——OCPP 桩是非浏览器客户端、握手不带 Origin 头，不受同源校验
        // 影响；回到 Spring 默认「带 Origin 仅同源」，不再用 "*" 放行任意来源。
    }
}
