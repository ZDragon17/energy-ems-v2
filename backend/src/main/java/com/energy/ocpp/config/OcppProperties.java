package com.energy.ocpp.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * OCPP 2.0.1 CSMS 配置（{@code energy.ocpp.*}）。
 *
 * <p>字段默认值与 {@code application.yml} 一致——配置块缺失时协议链路仍可启动，
 * 但帧上限/子协议等关键参数保持 fail-closed 的安全默认值。</p>
 */
@Data
@ConfigurationProperties(prefix = "energy.ocpp")
public class OcppProperties {

    /** 单帧文本最大字节/字符数，超限回 FormatError 并 close(1009)。 */
    private int maxFrameBytes = 65536;

    /** 服务端唯一协商的 OCPP 子协议。 */
    private String subprotocol = "ocpp2.0.1";

    /** BootNotification 应答中的心跳间隔（秒）。 */
    private int heartbeatIntervalSec = 60;

    /** 远程命令等待桩应答超时（毫秒，T04 使用）。 */
    private long commandTimeoutMs = 10000L;

    /** 幂等回执保留天数。 */
    private int receiptRetentionDays = 7;

    /** Authorize 是否默认放行（复审 M-12：默认 fail-closed；仅审计，不代表完成 IdToken 绑定）。 */
    private boolean authorizeAcceptAll = false;

    /** {@code authorize-accept-all=false} 时放行的 IdToken 白名单；未配置则一律 Invalid。 */
    private List<String> acceptedIdTokens = new ArrayList<>();

    /** DataTransfer 已知厂商白名单；未配置则一律 Rejected，不猜测厂商私有语义。 */
    private List<String> knownVendors = new ArrayList<>();

    /** 计费漏单补偿自动调度开关（默认开）；测试可用 properties 关闭后台自动扫描后手动调用 compensate()。 */
    private boolean compensationEnabled = true;

    /** 幂等回执过期清理自动调度开关（默认开）；测试可用 properties 关闭后台自动清理。 */
    private boolean receiptPurgeEnabled = true;
}
