package com.energy.common.observability.logdiag;

import java.util.Map;

/**
 * 日志诊断的外部出口（只读摘要出站）。
 *
 * <p>实现方只能发送由 {@link LogDiagService#renderSummary} 生成的摘要文本，
 * 不得转发原始日志行、message 或堆栈；具体目标由部署配置决定，默认禁用。
 * webhook 实现支持企业微信及接收相同 JSON 格式的通用接收方，不承诺钉钉兼容。</p>
 */
public interface LogDiagEgress {

    /** 出口标识（用于工具描述与结果回执）。 */
    String name();

    /** 是否已配置并可发送。 */
    boolean enabled();

    /**
     * 推送诊断摘要。
     *
     * @param title   摘要标题（如 traceId 或 scanId，不含敏感值）
     * @param summary 服务端生成的安全摘要（不含原始 message/堆栈）
     * @return 发送回执（至少含 ok、status/message；不回显目标地址、密钥或远端响应体）
     */
    Map<String, Object> send(String title, String summary);
}
