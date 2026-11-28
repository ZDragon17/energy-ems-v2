package com.energy.ocpp;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.service.DeviceInstanceService;
import com.energy.ocpp.config.OcppProperties;
import com.energy.ocpp.handler.AuthorizeHandler;
import com.energy.ocpp.handler.BootNotificationHandler;
import com.energy.ocpp.handler.DataTransferHandler;
import com.energy.ocpp.handler.FirmwareStatusNotificationHandler;
import com.energy.ocpp.handler.GetReportHandler;
import com.energy.ocpp.handler.HeartbeatHandler;
import com.energy.ocpp.handler.LogStatusNotificationHandler;
import com.energy.ocpp.handler.MeterValuesHandler;
import com.energy.ocpp.handler.NotifyReportHandler;
import com.energy.ocpp.handler.SecurityEventNotificationHandler;
import com.energy.ocpp.handler.StatusNotificationHandler;
import com.energy.ocpp.handler.TransactionEventHandler;
import com.energy.ocpp.mapper.OcppChargePointMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Answers.CALLS_REAL_METHODS;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 消息核心集成测试（T03 验收点）：合法 CALL→CALLRESULT、12 handler 唯一、
 * 未知 action→ProtocolError、幂等缓存回放、schema/帧长/SN 安全、registry 应答配对、
 * 每消息后 TenantContext 清空。
 *
 * <p>采用 Mockito 直接装配真实 {@link OcppDispatcher}/{@link OcppWebSocketEndpoint}，
 * 依赖全部 mock——不启动 Spring/DB，断言集中在协议与副作用调用上，稳定且快速。</p>
 */
class OcppDispatcherIT {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Long TENANT = 1L;
    private static final Long DEVICE = 7L;
    private static final Long SITE = 3L;
    private static final String CP = "CP-IT-001";
    private static final String SN = "SN-IT-001";

    private OcppProperties properties;
    private OcppSchemaValidator schemaValidator;
    private OcppReceiptService receiptService;
    private OcppSessionRegistry registry;
    private OcppRequestHandler handler;
    private OcppDispatcher dispatcher;
    private OcppWebSocketEndpoint endpoint;
    private WebSocketSession session;
    private Map<String, Object> attributes;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        properties = new OcppProperties();
        schemaValidator = mock(OcppSchemaValidator.class);   // 默认放行，字段校验单独测
        receiptService = mock(OcppReceiptService.class);
        registry = mock(OcppSessionRegistry.class);
        handler = mock(OcppRequestHandler.class);
        when(handler.action()).thenReturn("Heartbeat");
        dispatcher = new OcppDispatcher(List.of(handler));
        endpoint = newEndpoint(dispatcher);

        session = mock(WebSocketSession.class);
        attributes = new HashMap<>();
        attributes.put(OcppContext.SESSION_ATTRIBUTE, ctx());
        when(session.getAttributes()).thenReturn(attributes);
        when(session.getId()).thenReturn("session-it-1");
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private OcppContext ctx() {
        return new OcppContext(CP, DEVICE, TENANT, Set.of(SITE), SN, null);
    }

    private OcppWebSocketEndpoint newEndpoint(OcppDispatcher d) {
        return new OcppWebSocketEndpoint(properties, schemaValidator, receiptService, d, registry, MAPPER);
    }

    private void send(String frame) throws Exception {
        endpoint.handleTextMessage(session, new TextMessage(frame));
    }

    private List<JsonNode> sentFrames() throws Exception {
        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(session, atLeastOnce()).sendMessage(captor.capture());
        List<JsonNode> frames = new ArrayList<>();
        for (TextMessage text : captor.getAllValues()) {
            frames.add(MAPPER.readTree(text.getPayload()));
        }
        return frames;
    }

    private JsonNode firstSentFrame() throws Exception {
        return sentFrames().getFirst();
    }

    // ---------------- Dispatcher 本身 ----------------

    @Test
    @DisplayName("dispatcher：按 action 精确路由到已注册 handler")
    void dispatcherRoutesByAction() throws Exception {
        OcppRequestHandler second = mock(OcppRequestHandler.class);
        when(second.action()).thenReturn("StatusNotification");
        JsonNode expected = MAPPER.readTree("{\"status\":\"ok\"}");
        when(second.handle(any(OcppContext.class), any(JsonNode.class))).thenReturn(expected);
        OcppDispatcher d = new OcppDispatcher(List.of(handler, second));

        JsonNode actual = d.dispatch(ctx(), "StatusNotification", MAPPER.createObjectNode());

        assertEquals(expected, actual);
        assertEquals(2, d.size());
    }

    @Test
    @DisplayName("dispatcher：未注册 action → ProtocolFailure，映射为 ProtocolError")
    void dispatcherRejectsUnknownAction() {
        OcppDispatcher d = new OcppDispatcher(List.of(handler));

        OcppErrorMapper.ProtocolFailure ex = assertThrows(OcppErrorMapper.ProtocolFailure.class,
                () -> d.dispatch(ctx(), "UnimplementedAction", MAPPER.createObjectNode()));

        assertEquals(OcppErrorMapper.PROTOCOL_ERROR, OcppErrorMapper.map(ex).code());
        assertTrue(ex.getMessage().contains("UnimplementedAction"));
    }

    @Test
    @DisplayName("dispatcher：重复 action 在构造时启动失败（fail-fast）")
    void dispatcherFailsFastOnDuplicateAction() {
        OcppRequestHandler duplicate = mock(OcppRequestHandler.class);
        when(duplicate.action()).thenReturn("Heartbeat");

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> new OcppDispatcher(List.of(handler, duplicate)));

        assertTrue(ex.getMessage().contains("重复"));
    }

    @Test
    @DisplayName("12 个入站 Handler 的 action() 必须两两唯一（本期支持清单）")
    void allTwelveHandlersDeclareUniqueActions() {
        List<OcppRequestHandler> handlers = List.of(
                mock(AuthorizeHandler.class, CALLS_REAL_METHODS),
                mock(BootNotificationHandler.class, CALLS_REAL_METHODS),
                mock(DataTransferHandler.class, CALLS_REAL_METHODS),
                mock(FirmwareStatusNotificationHandler.class, CALLS_REAL_METHODS),
                mock(GetReportHandler.class, CALLS_REAL_METHODS),
                mock(HeartbeatHandler.class, CALLS_REAL_METHODS),
                mock(LogStatusNotificationHandler.class, CALLS_REAL_METHODS),
                mock(MeterValuesHandler.class, CALLS_REAL_METHODS),
                mock(NotifyReportHandler.class, CALLS_REAL_METHODS),
                mock(SecurityEventNotificationHandler.class, CALLS_REAL_METHODS),
                mock(StatusNotificationHandler.class, CALLS_REAL_METHODS),
                mock(TransactionEventHandler.class, CALLS_REAL_METHODS));

        List<String> actions = handlers.stream().map(OcppRequestHandler::action).toList();
        assertEquals(12, actions.size());
        assertEquals(12, new HashSet<>(actions).size(), "12 个 handler 的 action 必须互不相同");
        assertTrue(actions.contains("BootNotification"));
        assertTrue(actions.contains("Heartbeat"));
        assertTrue(actions.contains("TransactionEvent"));
        assertTrue(actions.contains("MeterValues"));
        assertEquals(12, new OcppDispatcher(handlers).size());
    }

    // ---------------- 端点：合法 / 幂等 ----------------

    @Test
    @DisplayName("合法 CALL → CALLRESULT，并回填 receipt 缓存；处理完 TenantContext 清空")
    void legalCallProducesCallResultAndCachesPayload() throws Exception {
        JsonNode response = MAPPER.readTree("{\"status\":\"Accepted\"}");
        when(handler.handle(any(OcppContext.class), any(JsonNode.class))).thenReturn(response);
        when(receiptService.findCached(eq(TENANT), eq(CP), anyString())).thenReturn(null);
        when(receiptService.reserve(any(OcppContext.class), anyString(), anyString())).thenReturn(true);

        send("[2,\"m-1\",\"Heartbeat\",{}]");

        JsonNode frame = firstSentFrame();
        assertEquals(3, frame.get(0).asInt());
        assertEquals("m-1", frame.get(1).asText());
        assertEquals("Accepted", frame.get(2).path("status").asText());
        verify(receiptService).reserve(any(OcppContext.class), eq("m-1"), eq("Heartbeat"));
        verify(receiptService).complete(eq(TENANT), eq(CP), eq("m-1"), eq(response));
        assertNull(TenantContext.getTenantId(), "每条消息结束必须 clear");
    }

    @Test
    @DisplayName("重复 messageId 命中 receipt 缓存：回回放帧且不二次执行 handler（计数器断言）")
    void duplicateMessageIdReplaysWithoutSecondExecution() throws Exception {
        AtomicInteger handlerCalls = new AtomicInteger();
        when(handler.handle(any(OcppContext.class), any(JsonNode.class))).thenAnswer(inv -> {
            handlerCalls.incrementAndGet();
            return MAPPER.readTree("{\"status\":\"Accepted\"}");
        });
        JsonNode cached = MAPPER.readTree("{\"status\":\"Accepted\",\"fromCache\":true}");
        when(receiptService.findCached(eq(TENANT), eq(CP), eq("m-1"))).thenReturn(null, cached);
        when(receiptService.reserve(any(OcppContext.class), anyString(), anyString())).thenReturn(true);

        send("[2,\"m-1\",\"Heartbeat\",{}]");
        send("[2,\"m-1\",\"Heartbeat\",{}]"); // 重连重放同一 messageId

        assertEquals(1, handlerCalls.get(), "重复帧绝不允许第二次执行 handler 副作用");
        List<JsonNode> frames = sentFrames();
        assertEquals(2, frames.size());
        assertEquals(true, frames.get(1).get(2).path("fromCache").asBoolean(), "第二帧必须回放缓存 payload");
        verify(receiptService, atLeastOnce()).findCached(eq(TENANT), eq(CP), eq("m-1"));
        assertNull(TenantContext.getTenantId());
    }

    @Test
    @DisplayName("并发占位冲突：轮询缓存回放，拿不到也绝不执行第二次 handler")
    void reserveConflictWaitsForCacheAndSkipsHandler() throws Exception {
        JsonNode cached = MAPPER.readTree("{\"status\":\"Accepted\"}");
        when(receiptService.findCached(eq(TENANT), eq(CP), eq("m-1"))).thenReturn(null, cached);
        when(receiptService.reserve(any(OcppContext.class), anyString(), anyString())).thenReturn(false);

        send("[2,\"m-1\",\"Heartbeat\",{}]");

        assertEquals("Accepted", firstSentFrame().get(2).path("status").asText(),
                "占位冲突方应回放先处理者写入的缓存响应");
        verify(handler, never()).handle(any(), any());
        // 占位冲突方只回读缓存、不执行第二次副作用，绝不自己写成功回执（复核 M-01 PENDING 路径）
        verifyNoSuccessReceiptCached();
        assertNull(TenantContext.getTenantId());
    }

    // ---------------- 端点：错误映射 ----------------

    @Test
    @DisplayName("schema 字段不合规 → CALLERROR(FormatError)，不执行 handler、不占位")
    void schemaViolationProducesFormatError() throws Exception {
        doThrowSchema(new BusinessException(400, "OCPP Heartbeat 字段不合规: extra"));

        send("[2,\"m-1\",\"Heartbeat\",{\"unexpected\":1}]");

        JsonNode frame = firstSentFrame();
        assertEquals(4, frame.get(0).asInt());
        assertEquals(OcppErrorMapper.FORMAT_ERROR, frame.get(2).asText());
        verify(handler, never()).handle(any(), any());
        verify(receiptService, never()).reserve(any(OcppContext.class), anyString(), anyString());
        // schema 违规在占位前即返回：绝不写成功回执、也无需清理占位（复核 M-01 路径）
        verifyNoSuccessReceiptCached();
        assertNull(TenantContext.getTenantId());
    }

    @Test
    @DisplayName("未知 action（无 handler）→ CALLERROR(ProtocolError)")
    void unknownActionProducesProtocolError() throws Exception {
        when(receiptService.findCached(eq(TENANT), eq(CP), anyString())).thenReturn(null);
        when(receiptService.reserve(any(OcppContext.class), anyString(), anyString())).thenReturn(true);

        send("[2,\"m-1\",\"TriggerMessage\",{}]");

        JsonNode frame = firstSentFrame();
        assertEquals(4, frame.get(0).asInt());
        assertEquals(OcppErrorMapper.PROTOCOL_ERROR, frame.get(2).asText());
        assertTrue(frame.get(3).asText().contains("TriggerMessage"));
        verify(handler, never()).handle(any(), any());
        // 未知 action 属 dispatch 失败：不缓存成功回执，并释放已占位的 PENDING
        verifyNoSuccessReceiptCached();
        verifyReservationReleased("m-1");
    }

    @Test
    @DisplayName("帧超 max-frame-bytes → CALLERROR(FormatError) + close(1009)")
    void oversizedFrameProducesFormatErrorAndClose() throws Exception {
        properties.setMaxFrameBytes(40);

        send("[2,\"m-1\",\"Heartbeat\",{\"pad\":\"" + "x".repeat(200) + "\"}]");

        JsonNode frame = firstSentFrame();
        assertEquals(4, frame.get(0).asInt());
        assertEquals(OcppErrorMapper.FORMAT_ERROR, frame.get(2).asText());
        ArgumentCaptor<CloseStatus> close = ArgumentCaptor.forClass(CloseStatus.class);
        verify(session).close(close.capture());
        assertEquals(1009, close.getValue().getCode());
        assertNull(TenantContext.getTenantId());
    }

    @Test
    @DisplayName("BootNotification SN 不符（SecurityFailure）→ CALLERROR(SecurityError)")
    void serialMismatchProducesSecurityError() throws Exception {
        OcppDispatcher throwing = mock(OcppDispatcher.class);
        when(throwing.dispatch(any(), anyString(), any()))
                .thenThrow(OcppErrorMapper.security("serial mismatch"));
        endpoint = newEndpoint(throwing);
        when(receiptService.findCached(eq(TENANT), eq(CP), anyString())).thenReturn(null);
        when(receiptService.reserve(any(OcppContext.class), anyString(), anyString())).thenReturn(true);

        send("[2,\"m-1\",\"BootNotification\",{\"reason\":\"PowerUp\",\"chargingStation\":{}}]");

        JsonNode frame = firstSentFrame();
        assertEquals(4, frame.get(0).asInt());
        assertEquals(OcppErrorMapper.SECURITY_ERROR, frame.get(2).asText());
        // dispatch 抛 SecurityFailure：不缓存成功回执，并释放 PENDING 占位
        verifyNoSuccessReceiptCached();
        verifyReservationReleased("m-1");
    }

    @Test
    @DisplayName("非法 JSON 帧 → CALLERROR(FormatError)，messageId 为空但帧合法")
    void malformedFrameProducesFormatError() throws Exception {
        send("this-is-not-json");

        JsonNode frame = firstSentFrame();
        assertEquals(4, frame.get(0).asInt());
        assertEquals("", frame.get(1).asText());
        assertEquals(OcppErrorMapper.FORMAT_ERROR, frame.get(2).asText());
        assertNull(TenantContext.getTenantId());
    }

    @Test
    @DisplayName("handler 抛未知异常 → CALLERROR(InternalError) 且不回显异常原文；上下文仍清空")
    void unknownExceptionMapsToInternalError() throws Exception {
        OcppDispatcher throwing = mock(OcppDispatcher.class);
        when(throwing.dispatch(any(), anyString(), any()))
                .thenThrow(new IllegalStateException("secret stack trace ak_topsecret"));
        endpoint = newEndpoint(throwing);
        when(receiptService.findCached(eq(TENANT), eq(CP), anyString())).thenReturn(null);
        when(receiptService.reserve(any(OcppContext.class), anyString(), anyString())).thenReturn(true);

        send("[2,\"m-1\",\"Heartbeat\",{}]");

        JsonNode frame = firstSentFrame();
        assertEquals(4, frame.get(0).asInt(), "必须回 CALLERROR 帧，绝不回成功 CALLRESULT");
        assertEquals(OcppErrorMapper.INTERNAL_ERROR, frame.get(2).asText());
        assertEquals("internal error", frame.get(3).asText());
        assertFalse(frame.toString().contains("ak_topsecret"));
        assertNull(TenantContext.getTenantId());
        // 复审 B-01/M-01：计费/dispatch 异常不得缓存成功回执，且必须清理 PENDING 占位
        verifyNoSuccessReceiptCached();
        verifyReservationReleased("m-1");
    }

    // ---------------- 端点：出站应答配对 ----------------

    @Test
    @DisplayName("CALLRESULT 到达 → registry.complete，且不回任何帧（防回声循环）")
    void callResultCompletesRegistryWithoutReply() throws Exception {
        send("[3,\"cmd-1\",{\"status\":\"Accepted\",\"transactionId\":\"tx-9\"}]");

        ArgumentCaptor<JsonNode> payload = ArgumentCaptor.forClass(JsonNode.class);
        verify(registry).complete(eq("cmd-1"), payload.capture(), isNull(), isNull());
        assertEquals("tx-9", payload.getValue().path("transactionId").asText());
        verify(session, never()).sendMessage(any(TextMessage.class));
        assertNull(TenantContext.getTenantId());
    }

    @Test
    @DisplayName("CALLERROR 到达 → registry.complete(errorCode/desc)，且不回任何帧")
    void callErrorCompletesRegistryWithoutReply() throws Exception {
        send("[4,\"cmd-2\",\"InternalError\",\"boom\",{\"detail\":1}]");

        ArgumentCaptor<JsonNode> payload = ArgumentCaptor.forClass(JsonNode.class);
        verify(registry).complete(eq("cmd-2"), payload.capture(), eq("InternalError"), eq("boom"));
        assertEquals(1, payload.getValue().path("detail").asInt());
        verify(session, never()).sendMessage(any(TextMessage.class));
        assertNull(TenantContext.getTenantId());
    }

    @Test
    @DisplayName("无 pending 的 CALLRESULT/CALLERROR：registry.complete 幂等忽略，不回帧")
    void unmatchedResponseIsIgnored() throws Exception {
        send("[3,\"not-pending\",{}]");
        send("[4,\"not-pending\",\"FormatError\",\"x\",{}]");

        verify(registry).complete(eq("not-pending"), any(), isNull(), isNull());
        verify(registry).complete(eq("not-pending"), any(), eq("FormatError"), eq("x"));
        verify(session, never()).sendMessage(any(TextMessage.class));
    }

    // ---------------- BootNotificationHandler 真实 SN 校验 ----------------

    @Test
    @DisplayName("BootNotificationHandler：payload SN 与绑定快照不符 → SecurityFailure")
    void bootHandlerRejectsForeignSerialNumber() throws Exception {
        BootNotificationHandler boot = bootHandler();
        JsonNode payload = MAPPER.readTree("""
                {"reason":"PowerUp","chargingStation":{"model":"M","vendorName":"V","serialNumber":"SN-FOREIGN"}}
                """);

        OcppErrorMapper.SecurityFailure ex = assertThrows(OcppErrorMapper.SecurityFailure.class,
                () -> boot.handle(ctx(), payload));

        assertEquals(OcppErrorMapper.SECURITY_ERROR, OcppErrorMapper.map(ex).code());
    }

    @Test
    @DisplayName("BootNotificationHandler：SN 一致 → Accepted 且 interval 取配置值")
    void bootHandlerAcceptsMatchingSerialNumber() throws Exception {
        BootNotificationHandler boot = bootHandler();
        JsonNode payload = MAPPER.readTree("""
                {"reason":"PowerUp","chargingStation":{"model":"M","vendorName":"V","serialNumber":"SN-IT-001"}}
                """);
        properties.setHeartbeatIntervalSec(77);

        JsonNode response = boot.handle(ctx(), payload);

        assertNotNull(response);
        assertEquals("Accepted", response.path("status").asText());
        assertEquals(77, response.path("interval").asInt());
        assertFalse(response.path("currentTime").asText().isBlank());
    }

    private BootNotificationHandler bootHandler() {
        OcppChargePointMapper cpMapper = mock(OcppChargePointMapper.class);
        DeviceInstanceMapper deviceMapper = mock(DeviceInstanceMapper.class);
        DeviceInstanceService deviceService = mock(DeviceInstanceService.class);
        DeviceInstance device = new DeviceInstance();
        device.setId(DEVICE);
        device.setSn(SN);
        when(deviceService.getBySn(SN)).thenReturn(device);
        return new BootNotificationHandler(cpMapper, deviceMapper, deviceService, properties, MAPPER);
    }

    private void doThrowSchema(BusinessException ex) {
        org.mockito.Mockito.doThrow(ex).when(schemaValidator).validateRequest(anyString(), any(JsonNode.class));
    }

    /** 复审 B-01：任何 dispatch 失败路径都绝不把成功回执写进缓存（complete 两个重载都不许调用）。 */
    private void verifyNoSuccessReceiptCached() {
        verify(receiptService, never()).complete(any(), anyString(), anyString(), any(JsonNode.class));
        verify(receiptService, never()).complete(any(OcppContext.class), anyString(), any(JsonNode.class));
    }

    /** 复审 M-01：dispatch 失败必须释放该 messageId 的 PENDING 占位，供桩同 messageId 重试。 */
    private void verifyReservationReleased(String msgId) {
        verify(receiptService).deleteReservation(eq(TENANT), eq(CP), eq(msgId));
    }
}
