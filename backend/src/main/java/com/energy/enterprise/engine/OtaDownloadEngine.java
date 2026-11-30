package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * OTA 设备侧下载协议引擎。
 *
 * <p>覆盖：分片计划 → 严格连续的分片接收（乱序、重叠、越界一律拒绝）→
 * 断点续传位置 → 哈希与签名校验 → 完成后健康判定与自动回滚。</p>
 */
public final class OtaDownloadEngine {

    public static final String ALGORITHM_VERSION = "ota-download-v1";

    private OtaDownloadEngine() {
    }

    /** 下载会话状态。 */
    public record DownloadSession(
            long id,
            String sn,
            String firmwareCode,
            String version,
            long totalSize,
            long chunkSize,
            long transferredBytes,
            long resumeOffset,
            String checksumSha256,
            String signature,
            String status,
            String failureReason) {
    }

    /** 分片接收结果。 */
    public record ChunkResult(DownloadSession session, boolean accepted, String reason) {
    }

    /** 校验结果。 */
    public record VerifyResult(boolean verified, String reason) {
    }

    /** 回滚判定。 */
    public record RollbackDecision(boolean rollback, String reason) {
    }

    /** 建立下载计划（断点续传起点为 0）。 */
    public static DownloadSession plan(long id, String sn, String firmwareCode,
            String version, long totalSize, long chunkSize,
            String checksumSha256, String signature) {
        if (totalSize <= 0 || chunkSize <= 0) {
            throw new BusinessException("固件大小与分片大小必须大于 0");
        }
        if (checksumSha256 == null || !checksumSha256.matches("[0-9a-fA-F]{64}")) {
            throw new BusinessException("固件 sha256 非法");
        }
        return new DownloadSession(id, sn, firmwareCode, version, totalSize, chunkSize,
                0L, 0L, checksumSha256.toLowerCase(), signature, "planned", null);
    }

    /** 接收一个分片：必须从当前续传位置开始，长度不得超过剩余总量。 */
    public static ChunkResult acceptChunk(DownloadSession session, long offset, long length) {
        if (session == null) {
            throw new BusinessException("下载会话为空");
        }
        if ("completed".equals(session.status()) || "verified".equals(session.status())) {
            return new ChunkResult(session, false, "会话已结束，拒绝继续下载");
        }
        if (offset != session.resumeOffset()) {
            return new ChunkResult(session, false,
                    "分片偏移不连续：期望 " + session.resumeOffset() + "，实际 " + offset);
        }
        if (length <= 0) {
            return new ChunkResult(session, false, "分片长度非法");
        }
        long remaining = session.totalSize() - session.transferredBytes();
        if (length > remaining) {
            return new ChunkResult(session, false, "分片超出剩余总量");
        }
        long transferred = session.transferredBytes() + length;
        DownloadSession updated = new DownloadSession(session.id(), session.sn(),
                session.firmwareCode(), session.version(), session.totalSize(), session.chunkSize(),
                transferred, transferred, session.checksumSha256(), session.signature(),
                "downloading", null);
        return new ChunkResult(updated, true, "分片已接收");
    }

    /** 断点续传位置（设备重连后从这里继续）。 */
    public static long resumeOffset(DownloadSession session) {
        return session == null ? 0L : session.resumeOffset();
    }

    /** 校验整体哈希与签名。 */
    public static VerifyResult verify(DownloadSession session, String computedSha256) {
        if (session == null) {
            throw new BusinessException("下载会话为空");
        }
        if (session.transferredBytes() != session.totalSize()) {
            return new VerifyResult(false, "下载未完成：" + session.transferredBytes()
                    + "/" + session.totalSize());
        }
        if (computedSha256 == null || !computedSha256.equalsIgnoreCase(session.checksumSha256())) {
            return new VerifyResult(false, "固件哈希校验不通过");
        }
        if (session.signature() != null && !session.signature().isBlank()) {
            return verifySignature(session, computedSha256);
        }
        return new VerifyResult(true, "校验通过");
    }

    /** 签名校验：签名串为 sha256:&lt;hex&gt; 形式，hex 与哈希一致方通过。 */
    private static VerifyResult verifySignature(DownloadSession session, String computedSha256) {
        String signature = session.signature().trim();
        if (!signature.startsWith("sha256:")) {
            return new VerifyResult(false, "签名格式非法：应为 sha256:<hex>");
        }
        String signed = signature.substring("sha256:".length()).trim();
        if (!signed.equalsIgnoreCase(computedSha256)) {
            return new VerifyResult(false, "签名与固件哈希不一致");
        }
        return new VerifyResult(true, "签名校验通过");
    }

    /**
     * 自动回滚判定：设备升级后健康指标不达标即回滚。
     *
     * @param successRate 升级后成功率（0..1）
     * @param latencyPenaltyMs 升级后时延劣化（毫秒，越小越好）
     * @param minSuccessRate 允许的最低成功率
     * @param maxLatencyPenaltyMs 允许的最大时延劣化
     */
    public static RollbackDecision autoRollback(BigDecimal successRate,
            long latencyPenaltyMs, BigDecimal minSuccessRate, long maxLatencyPenaltyMs) {
        BigDecimal rate = successRate == null ? BigDecimal.ZERO : successRate;
        BigDecimal floor = minSuccessRate == null ? new BigDecimal("0.95") : minSuccessRate;
        if (rate.compareTo(floor) < 0) {
            return new RollbackDecision(true, "升级后成功率 "
                    + rate.setScale(4, RoundingMode.HALF_UP)
                    + " 低于阈值 " + floor.setScale(4, RoundingMode.HALF_UP));
        }
        if (latencyPenaltyMs > maxLatencyPenaltyMs) {
            return new RollbackDecision(true, "升级后时延劣化 " + latencyPenaltyMs
                    + "ms 超过阈值 " + maxLatencyPenaltyMs + "ms");
        }
        return new RollbackDecision(false, "健康指标达标，无需回滚");
    }
}
