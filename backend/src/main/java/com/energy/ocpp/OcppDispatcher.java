package com.energy.ocpp;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * OCPP action 路由：由 Spring 注入全部 {@link OcppRequestHandler} 建表。
 *
 * <p>重复 action 直接启动失败（与 ProtocolRegistry 同风格）；
 * 未注册 action 抛 ProtocolError，绝不静默 ACK 未实现的协议能力。</p>
 */
@Component
public class OcppDispatcher {

    private final Map<String, OcppRequestHandler> handlers;

    /**
     * 构造分发器。
     *
     * @param handlerList Spring 容器中的全部入站处理器
     */
    public OcppDispatcher(List<OcppRequestHandler> handlerList) {
        Map<String, OcppRequestHandler> map = new HashMap<>();
        for (OcppRequestHandler handler : handlerList) {
            if (map.putIfAbsent(handler.action(), handler) != null) {
                throw new IllegalStateException("重复的 OCPP handler action: " + handler.action());
            }
        }
        this.handlers = Map.copyOf(map);
    }

    /**
     * 按 action 分发。
     *
     * @param ctx     会话上下文
     * @param action  OCPP action
     * @param payload 已通过 schema 校验的 Request payload
     * @return Response payload
     */
    public JsonNode dispatch(OcppContext ctx, String action, JsonNode payload) {
        OcppRequestHandler handler = handlers.get(action);
        if (handler == null) {
            throw OcppErrorMapper.protocol("unsupported action: " + action);
        }
        return handler.handle(ctx, payload);
    }

    /**
     * 已注册 action 数（供启动日志与测试自检）。
     *
     * @return 处理器数量
     */
    public int size() {
        return handlers.size();
    }
}
