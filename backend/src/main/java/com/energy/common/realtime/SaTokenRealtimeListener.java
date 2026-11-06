package com.energy.common.realtime;

import cn.dev33.satoken.listener.SaTokenListenerForSimple;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Sa-Token 会话事件 → SSE 关流桥接：注销 / 踢下线 / 顶替时立即关闭本实例上
 * 该 token 的 SSE 连接，保证撤权后旧权限数据不再送达既有事件流。
 *
 * <p>为什么挂监听器而不是每个业务点手工关流：所有 {@code StpUtil.logout/kickout}
 * 调用（改密、停号、站点解绑、角色变更、租户停用……）统一经 Sa-Token 事件中心
 * 回调到此，无需逐一接线。Sa-Token Spring Boot 装配自动收集 SaTokenListener Bean。</p>
 *
 * <p>多实例边界：本监听器只覆盖「本实例发起的注销」；远端实例注销后，
 * 共享 Redis 会话已失效，由 {@link RealtimePushService} 发送前 token 校验与
 * 身份巡检收敛（下一业务帧前拒绝，空闲流最长一个巡检周期后关闭）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SaTokenRealtimeListener extends SaTokenListenerForSimple {

    private final RealtimePushService pushService;

    @Override
    public void doLogout(String loginType, Object loginId, String token) {
        pushService.disconnectToken(token);
    }

    @Override
    public void doKickout(String loginType, Object loginId, String token) {
        pushService.disconnectToken(token);
    }

    @Override
    public void doReplaced(String loginType, Object loginId, String token) {
        pushService.disconnectToken(token);
    }
}
