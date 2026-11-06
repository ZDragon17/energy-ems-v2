package com.energy.common.realtime;

import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 实时事件流接口（SSE）。
 *
 * <p>登录即连（Sa-Token 拦截器强制），事件按租户与可见站点过滤；
 * 前端 fetch 流式消费（EventSource 无法带 Authorization 头）。</p>
 */
@RestController
@RequestMapping("/api/realtime")
@RequiredArgsConstructor
public class RealtimeController {

    private final RealtimePushService pushService;

    /**
     * 订阅实时事件流。
     *
     * <p>事件：connected（订阅成功）、alert.fired（新告警）、telemetry.tick（遥测冲刷信号）、
     * workorder.changed（工单变更）。注释行 ：ping 为心跳。</p>
     *
     * @return SSE 事件流
     */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        return pushService.subscribe();
    }
}
