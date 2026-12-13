package com.energy.ocpp;

import org.springframework.web.socket.WebSocketSession;

import java.util.Set;

/**
 * OCPP 会话上下文：握手鉴权成功后由绑定服务生成，存于 WebSocketSession attributes。
 *
 * <p>只保存非敏感快照（不含明文 Key），每条消息处理时据此恢复
 * {@code TenantContext}，不接受消息体内携带的租户/站点信息。</p>
 *
 * @param chargePointId 桩编号
 * @param deviceId      绑定的设备ID
 * @param tenantId      设备归属租户ID
 * @param siteIds       握手时从 DB 快照得到的可见站点集合
 * @param sn            设备序列号（BootNotification SN 校验基准）
 * @param socket        当前连接；握手阶段尚未建立时为 null
 */
public record OcppContext(String chargePointId, Long deviceId, Long tenantId,
                          Set<Long> siteIds, String sn, WebSocketSession socket) {

    /** WebSocketSession attributes 中存放上下文的键（只允许放本对象）。 */
    public static final String SESSION_ATTRIBUTE = "ocpp.session";

    /**
     * 连接建立后补全 socket 引用。
     *
     * @param socket 已建立的 WebSocket 会话
     * @return 新的上下文实例
     */
    public OcppContext withSocket(WebSocketSession socket) {
        return new OcppContext(chargePointId, deviceId, tenantId, siteIds, sn, socket);
    }
}
