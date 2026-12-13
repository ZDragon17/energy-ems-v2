package com.energy.common.security;

import cn.dev33.satoken.stp.StpUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 会话统一注销入口：站点解绑 / 角色变更 / 停号 / 租户停用等撤权动作后，
 * 在 <b>事务提交后</b> 注销目标用户全部会话（全端下线）。
 *
 * <p>为什么必须 afterCommit：旧实现（如停用/删号/重置密码处的 {@code StpUtil.logout}）
 * 在事务提交前执行——后续业务数据回滚时用户已被踢出，「保存失败仍被下线」的假故障。
 * afterCommit 只在提交成功后回调，回滚路径零副作用。</p>
 *
 * <p>无事务上下文时立即注销（告警评估链等非事务调用方语义不变）。
 * 注销经 {@code StpUtil.logout(loginId)} 走 Sa-Token 事件中心，
 * {@link com.energy.common.realtime.SaTokenRealtimeListener} 监听后关闭该用户全部 SSE。</p>
 *
 * <p><b>不要在自己的 afterCommit 回调里再调用 afterCommit 变体</b>——提交事件已派发完毕，
 * 新注册的同步不会被执行；该场景用 {@link #revokeUsersNow(Collection)}。</p>
 */
@Slf4j
@Service
public class SessionRevocationService {

    /**
     * 事务提交后注销单个用户全部会话。
     *
     * @param userId 用户ID
     */
    public void revokeUserAfterCommit(Long userId) {
        if (userId == null) {
            return;
        }
        revokeUsersAfterCommit(java.util.List.of(userId));
    }

    /**
     * 事务提交后批量注销用户全部会话（去重；空集 no-op）。
     *
     * @param userIds 用户ID集合
     */
    public void revokeUsersAfterCommit(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        Set<Long> ids = new LinkedHashSet<>(userIds);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    logoutAll(ids);
                }
            });
        } else {
            logoutAll(ids);
        }
    }

    /**
     * 立即批量注销（非事务上下文，或已在 afterCommit 回调内）。
     *
     * @param userIds 用户ID集合
     */
    public void revokeUsersNow(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        logoutAll(new LinkedHashSet<>(userIds));
    }

    private void logoutAll(Set<Long> userIds) {
        for (Long userId : userIds) {
            try {
                // 全端下线：该 loginId 名下所有 token 全部失效；
                // Sa-Token 事件中心回调实时监听器关闭对应 SSE 连接
                StpUtil.logout(userId);
            } catch (Exception e) {
                // 单个用户注销失败不阻断其余用户（会话存储故障等），撤权主事务已提交
                log.warn("会话注销失败, userId={}", userId, e);
            }
        }
    }
}
