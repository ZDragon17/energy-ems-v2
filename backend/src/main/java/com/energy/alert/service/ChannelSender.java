package com.energy.alert.service;

import com.energy.alert.entity.AlertChannel;

import java.net.URI;
import java.util.Map;

/**
 * 通知渠道发送器（按 type 分发的策略接口）。
 *
 * <p>每个 {@link AlertChannel#getType()} 对应一个实现；发送为尽力而为
 * （best-effort），异常由调用方吞掉并计数，不阻断告警主链路。</p>
 *
 * <p>本接口同时服务真实分发与「测试」端点：两处只差消息文案。</p>
 */
public interface ChannelSender {

    /** 本发送器处理的渠道类型（与 alert_channel.type 白名单一致） */
    String type();

    /**
     * 发送一条通知。
     *
     * @param channel 渠道配置（url/secret/config 已通过保存校验）
     * @param uri     经 OutboundUrlGuard 校验后的目标（email 等非 HTTP 类型为 null）
     * @param text    已渲染的告警正文（markdown 纯文本）
     * @param fields  结构化告警字段（tenantId/siteId/recordId/ruleId/level/metric/value/
     *                message/type），供需要结构化 payload 的实现（如 webhook）使用；
     *                「测试」端点传 null 时实现按占位值构造
     * @return 对端结果：ok / status / message；实现不得抛出异常（内部捕获）
     */
    Map<String, Object> send(AlertChannel channel, URI uri, String text, Map<String, Object> fields);
}