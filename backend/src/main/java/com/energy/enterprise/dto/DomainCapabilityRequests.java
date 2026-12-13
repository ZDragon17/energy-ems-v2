package com.energy.enterprise.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 领域能力引擎的请求模型集合。
 *
 * <p>按领域分组为嵌套静态类，避免为每种请求单独建文件。沿用仓库既有约定使用
 * Lombok POJO（而非 record）作为 HTTP 请求体：请求体反序列化与全局 Jackson
 * 配置保持同一条路径，避免记录类型在部分转换器下不可用。</p>
 */
public final class DomainCapabilityRequests {

    private DomainCapabilityRequests() {
    }

    /** 市场清算请求。 */
    @Data
    public static class MarketClearing {
        private Long siteId;
        private String period;
        private String market;
        private String product;
        private String baselineMethod;
        private List<BigDecimal> baselineSamples;
        private Integer highX;
        private BigDecimal scheduledKwh;
        private BigDecimal measuredKwh;
        private BigDecimal deadbandKwh;
        private BigDecimal penaltyCoefficient;
        private BigDecimal capacityObligationKw;
        private BigDecimal capacityPricePerKw;
        private String currency;
    }

    /** 总账分录行。 */
    @Data
    public static class GlLine {
        private String accountCode;
        private String direction;
        private BigDecimal amount;
        private BigDecimal taxAmount;
        private String currency;
        private BigDecimal fxRate;
    }

    /** 总账过账请求。 */
    @Data
    public static class GlPosting {
        private Long siteId;
        private String period;
        private LocalDate entryDate;
        private String sourceType;
        private String sourceId;
        private String description;
        private List<GlLine> lines;
    }

    /** 总账红字冲销请求。 */
    @Data
    public static class GlReversal {
        private Long siteId;
        private String period;
        private String entryNo;
        private LocalDate entryDate;
        private String reason;
    }

    /** 总账科目请求。 */
    @Data
    public static class GlAccountRequest {
        /** 可选：站点。平台超管跨租户时用站点所属租户归属科目；缺省按当前租户 */
        private Long siteId;
        private String code;
        private String name;
        private String accountType;
        private String normalBalance;
        private String currency;
    }

    /** OTA 下载计划请求。 */
    @Data
    public static class OtaPlan {
        private Long siteId;
        private Long deviceId;
        private String sn;
        private String firmwareCode;
        private String version;
        private long totalSize;
        private long chunkSize;
        private String checksumSha256;
        private String signature;
    }

    /** OTA 分片请求。 */
    @Data
    public static class OtaChunk {
        private Long sessionId;
        private long offset;
        private long length;
    }

    /** OTA 校验请求。 */
    @Data
    public static class OtaVerify {
        private Long sessionId;
        private String computedSha256;
    }

    /** OTA 回滚判定请求。 */
    @Data
    public static class OtaRollback {
        private Long sessionId;
        private BigDecimal successRate;
        private long latencyPenaltyMs;
        private BigDecimal minSuccessRate;
        private long maxLatencyPenaltyMs;
    }

    /** 数据质量检测请求。 */
    @Data
    public static class DataQualityDetect {
        private Long siteId;
        private Long deviceId;
        private String metric;
        private String kind;
        private List<BigDecimal> history;
        private BigDecimal baselineMean;
        private BigDecimal currentMean;
        private BigDecimal threshold;
        private BigDecimal tolerancePct;
    }

    /** 多能源平衡请求。 */
    @Data
    public static class EnergyBalance {
        private Long siteId;
        private String medium;
        private BigDecimal temperatureC;
        private BigDecimal pressureMpa;
        private BigDecimal volume;
        private BigDecimal referenceTemperatureC;
        private BigDecimal referencePressureMpa;
        private BigDecimal inputEnergy;
        private BigDecimal lossPct;
        private BigDecimal efficiency;
        private BigDecimal tolerancePct;
        private Map<String, BigDecimal> inputs;
        private Map<String, BigDecimal> outputs;
    }

    /** 联锁判定请求。 */
    @Data
    public static class InterlockCheck {
        private Long siteId;
        private List<InterlockCondition> conditions;
        private Map<String, Object> context;
    }

    /** 联锁条件。 */
    @Data
    public static class InterlockCondition {
        private String code;
        private String field;
        private String operator;
        private String expected;
        private Boolean blocking;
    }

    /** 外部系统同步请求。 */
    @Data
    public static class IntegrationSync {
        private Long siteId;
        private String systemCode;
        private String direction;
        private String resource;
        private String idempotencyKey;
        private String payload;
        private long intervalSeconds;
        private Integer maxAttempts;
    }

    /** 外部系统回调验签请求。 */
    @Data
    public static class IntegrationCallback {
        private String secret;
        private long timestamp;
        private String payload;
        private String signature;
    }

    /** AI 训练状态推进请求。 */
    @Data
    public static class AiTrainingTransition {
        private Long siteId;
        private String featureCode;
        private String currentState;
        private String event;
        private String algorithm;
        private String datasetCode;
    }

    /** AI 实验分流请求。 */
    @Data
    public static class AiExperiment {
        private Long siteId;
        private String experimentCode;
        private String subjectId;
        private List<String> variants;
        private Integer bucketCount;
    }

    /** AI 漂移监控请求。 */
    @Data
    public static class AiDrift {
        private Long siteId;
        private String modelVersion;
        private Map<String, BigDecimal> expected;
        private Map<String, BigDecimal> actual;
        private BigDecimal threshold;
    }
}
