package com.energy.common.security;

import cn.dev33.satoken.stp.StpUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;

/**
 * 撤权注销时序：只在事务提交后执行；回滚不注销；无事务立即注销且去重。
 */
class SessionRevocationServiceTest {

    private final SessionRevocationService service = new SessionRevocationService();

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void logoutRunsOnlyAfterCommit() {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            TransactionSynchronizationManager.initSynchronization();
            service.revokeUserAfterCommit(42L);
            stp.verify(() -> StpUtil.logout(42L), times(0));

            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCommit();
            }
            stp.verify(() -> StpUtil.logout(42L), times(1));
        }
    }

    @Test
    void rollbackDoesNotLogout() {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            TransactionSynchronizationManager.initSynchronization();
            service.revokeUsersAfterCommit(List.of(1L, 2L, 2L));
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            stp.verify(() -> StpUtil.logout(1L), times(0));
            stp.verify(() -> StpUtil.logout(2L), times(0));
        }
    }

    @Test
    void noTransactionRevokesImmediatelyWithDedup() {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            service.revokeUsersAfterCommit(List.of(1L, 1L, 2L));
            stp.verify(() -> StpUtil.logout(1L), times(1));
            stp.verify(() -> StpUtil.logout(2L), times(1));
        }
    }

    @Test
    void immediateRevokeWorksInsideAfterCommitCallback() {
        try (MockedStatic<StpUtil> stp = mockStatic(StpUtil.class)) {
            // afterCommit 回调期间同步仍处于 active：afterCommit 变体不会被执行，
            // 必须用 revokeUsersNow（租户停用联动即此场景）
            TransactionSynchronizationManager.initSynchronization();
            service.revokeUsersNow(List.of(9L));
            stp.verify(() -> StpUtil.logout(9L), times(1));
        }
    }
}
