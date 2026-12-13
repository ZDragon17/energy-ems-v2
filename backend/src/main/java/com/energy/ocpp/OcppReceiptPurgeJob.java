package com.energy.ocpp;

import com.energy.common.context.TenantContext;
import com.energy.ocpp.config.OcppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * OCPP 幂等回执保留期清理（复审 M-01）：把已具备配置/方法/XML 却从未挂接的
 * {@link OcppReceiptService#purgeExpired(int)} 落到调度，7 天保留不再只增不删。
 *
 * <p>调度线程无 TenantContext（行级过滤器旁路=全租户清理，与 WorkOrderOutboxRelay 同惯例）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OcppReceiptPurgeJob {

    private final OcppReceiptService receiptService;
    private final OcppProperties properties;

    /** 自动调度入口：开关关闭时仅 @Scheduled 空转，清理逻辑不被触发。 */
    @Scheduled(cron = "0 20 3 * * *")
    public void scheduled() {
        if (!properties.isReceiptPurgeEnabled()) {
            return;
        }
        purge();
    }

    /** 纯清理逻辑：public、不判任何开关，便于后续回归手动调用。 */
    public void purge() {
        TenantContext.clear(); // 无上下文：跨租户全清
        try {
            receiptService.purgeExpired(properties.getReceiptRetentionDays());
            log.info("event=ocpp.receipt.purge days={}", properties.getReceiptRetentionDays());
        } catch (RuntimeException e) {
            log.warn("event=ocpp.receipt.purge.failed cause={}", e.getClass().getSimpleName());
        } finally {
            TenantContext.clear();
        }
    }
}
