package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** OTA 下载协议引擎单测。 */
class OtaDownloadEngineTest {

    private static final String SHA = "a".repeat(64);

    private static OtaDownloadEngine.DownloadSession plan() {
        return OtaDownloadEngine.plan(1L, "SN-1", "fw-1", "1.0.0", 1000L, 400L, SHA, null);
    }

    @Test
    @DisplayName("分片必须连续，乱序与越界被拒")
    void chunkOrderingEnforced() {
        OtaDownloadEngine.DownloadSession session = plan();
        OtaDownloadEngine.ChunkResult first =
                OtaDownloadEngine.acceptChunk(session, 0, 400);
        assertTrue(first.accepted());
        assertEquals(400L, first.session().resumeOffset());
        OtaDownloadEngine.ChunkResult outOfOrder =
                OtaDownloadEngine.acceptChunk(first.session(), 800, 200);
        assertFalse(outOfOrder.accepted());
        OtaDownloadEngine.ChunkResult overflow =
                OtaDownloadEngine.acceptChunk(first.session(), 400, 900);
        assertFalse(overflow.accepted());
    }

    @Test
    @DisplayName("断点续传从已收位置继续")
    void resumeFromOffset() {
        OtaDownloadEngine.DownloadSession session = plan();
        OtaDownloadEngine.ChunkResult first =
                OtaDownloadEngine.acceptChunk(session, 0, 400);
        assertEquals(400L, OtaDownloadEngine.resumeOffset(first.session()));
        OtaDownloadEngine.ChunkResult second =
                OtaDownloadEngine.acceptChunk(first.session(), 400, 400);
        assertTrue(second.accepted());
        assertEquals(800L, second.session().resumeOffset());
    }

    @Test
    @DisplayName("哈希不符与未下载完均校验失败")
    void verificationFails() {
        OtaDownloadEngine.DownloadSession session = plan();
        OtaDownloadEngine.VerifyResult incomplete =
                OtaDownloadEngine.verify(session, SHA);
        assertFalse(incomplete.verified());
        OtaDownloadEngine.DownloadSession done = new OtaDownloadEngine.DownloadSession(
                1L, "SN-1", "fw-1", "1.0.0", 1000L, 400L, 1000L, 1000L, SHA, null,
                "downloading", null);
        assertFalse(OtaDownloadEngine.verify(done, "b".repeat(64)).verified());
        assertTrue(OtaDownloadEngine.verify(done, SHA).verified());
    }

    @Test
    @DisplayName("签名与哈希不一致时校验失败")
    void signatureMismatchRejected() {
        OtaDownloadEngine.DownloadSession done = new OtaDownloadEngine.DownloadSession(
                1L, "SN-1", "fw-1", "1.0.0", 1000L, 400L, 1000L, 1000L, SHA,
                "sha256:" + "c".repeat(64), "downloading", null);
        assertFalse(OtaDownloadEngine.verify(done, SHA).verified());
    }

    @Test
    @DisplayName("健康指标不达标触发自动回滚")
    void autoRollbackOnUnhealthyMetrics() {
        OtaDownloadEngine.RollbackDecision low = OtaDownloadEngine.autoRollback(
                new BigDecimal("0.80"), 100L, new BigDecimal("0.95"), 500L);
        assertTrue(low.rollback());
        OtaDownloadEngine.RollbackDecision slow = OtaDownloadEngine.autoRollback(
                new BigDecimal("0.99"), 900L, new BigDecimal("0.95"), 500L);
        assertTrue(slow.rollback());
        OtaDownloadEngine.RollbackDecision healthy = OtaDownloadEngine.autoRollback(
                new BigDecimal("0.99"), 100L, new BigDecimal("0.95"), 500L);
        assertFalse(healthy.rollback());
    }

    @Test
    @DisplayName("非法固件大小与哈希被拒")
    void invalidPlanRejected() {
        assertThrows(BusinessException.class,
                () -> OtaDownloadEngine.plan(1L, "SN", "fw", "1", 0L, 100L, SHA, null));
        assertThrows(BusinessException.class,
                () -> OtaDownloadEngine.plan(1L, "SN", "fw", "1", 10L, 100L, "short", null));
    }
}
