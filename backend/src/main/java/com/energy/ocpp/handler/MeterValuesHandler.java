package com.energy.ocpp.handler;

import com.energy.common.exception.BusinessException;
import com.energy.device.dto.TelemetryReportRequest;
import com.energy.device.service.TelemetryService;
import com.energy.ocpp.OcppContext;
import com.energy.ocpp.OcppLogSanitizer;
import com.energy.ocpp.OcppMeteringMapper;
import com.energy.ocpp.OcppRequestHandler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * MeterValues（✅ 完整）：映射后走现有 {@link TelemetryService#report} 链路落库。
 *
 * <p>单条采样失败只计数并跳过，不让一帧中的坏样本拖垮整帧应答。
 * OCPP 桩已被 ChargeSessionService.scan() 排除，不会触发双计费（T04）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MeterValuesHandler implements OcppRequestHandler {

    private final OcppMeteringMapper meteringMapper;
    private final TelemetryService telemetryService;
    private final ObjectMapper objectMapper;

    @Override
    public String action() {
        return "MeterValues";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        List<TelemetryReportRequest> reports = meteringMapper.map(ctx, payload.path("meterValue"));
        int failed = 0;
        for (TelemetryReportRequest request : reports) {
            try {
                telemetryService.report(request);
            } catch (BusinessException e) {
                failed++;
                log.debug("event=ocpp.meter.report.rejected cp={} metric={} code={}",
                        OcppLogSanitizer.cpId(ctx.chargePointId()), request.getMetric(), e.getCode());
            }
        }
        if (failed > 0 || meteringMapper.droppedCount() > 0) {
            log.info("event=ocpp.meter.summary cp={} accepted={} rejected={} droppedTotal={}",
                    OcppLogSanitizer.cpId(ctx.chargePointId()), reports.size() - failed,
                    failed, meteringMapper.droppedCount());
        }
        return objectMapper.createObjectNode();
    }
}
