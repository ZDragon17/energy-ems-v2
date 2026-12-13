package com.energy.ocpp.handler;

import com.energy.ocpp.OcppContext;
import com.energy.ocpp.OcppLogSanitizer;
import com.energy.ocpp.OcppRequestHandler;
import com.energy.ocpp.config.OcppProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * DataTransfer（🟡 合法应答 + 审计）：已知 vendor 记录摘要，未知 vendor 回 Rejected。
 *
 * <p>厂商私有业务解析是待扩展项——不假装支持未知协议。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataTransferHandler implements OcppRequestHandler {

    private final OcppProperties properties;
    private final ObjectMapper objectMapper;

    @Override
    public String action() {
        return "DataTransfer";
    }

    @Override
    public JsonNode handle(OcppContext ctx, JsonNode payload) {
        String vendorId = OcppRequestHandler.text(payload, "vendorId");
        String messageId = OcppRequestHandler.text(payload, "messageId");
        boolean known = vendorId != null && properties.getKnownVendors().contains(vendorId);
        // 只记摘要与 hash，不打印/入库 payload 原文（可能含厂商敏感数据）
        log.info("event=ocpp.datatransfer cp={} vendor={} message={} dataHash={} accepted={}",
                OcppLogSanitizer.cpId(ctx.chargePointId()),
                OcppLogSanitizer.excerpt(vendorId, 64),
                OcppLogSanitizer.excerpt(messageId, 36),
                OcppLogSanitizer.digest(payload.path("data").toString()),
                known);

        ObjectNode response = objectMapper.createObjectNode();
        response.put("status", known ? "Accepted" : "Rejected");
        return response;
    }
}
