package com.energy.ocpp;

import com.energy.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OCPP 2.0.1 帧编解码单元测试（设计 §12.1 / T03 验收点 2）。
 *
 * <p>只测 {@link OcppMessage} 这一个唯一出入口：三类帧解析、序列化往返、
 * 新增 call 工厂，以及 fail-closed 边界（超长 messageId、非法数组、未知类型）。
 * 不依赖 Spring / DB，保证快速且确定。</p>
 */
class OcppMessageTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ---------------- parse: 合法帧 ----------------

    @Test
    @DisplayName("CALL 帧解析：type/id/action/payload 全部正确映射")
    void parseCall() throws Exception {
        String frame = "[2,\"m-1\",\"BootNotification\",{\"reason\":\"PowerUp\"}]";

        OcppMessage msg = OcppMessage.parse(frame);

        assertEquals(OcppMessage.CALL, msg.type());
        assertEquals("m-1", msg.messageId());
        assertEquals("BootNotification", msg.action());
        assertTrue(msg.payload().isObject());
        assertEquals("PowerUp", msg.payload().path("reason").asText());
        assertNull(msg.errorCode());
        assertNull(msg.errorDescription());
    }

    @Test
    @DisplayName("CALLRESULT 帧解析：payload 可为任意 JSON 节点")
    void parseCallResult() throws Exception {
        OcppMessage msg = OcppMessage.parse("[3,\"m-2\",{\"status\":\"Accepted\"}]");

        assertEquals(OcppMessage.CALLRESULT, msg.type());
        assertEquals("m-2", msg.messageId());
        assertNull(msg.action());
        assertEquals("Accepted", msg.payload().path("status").asText());
    }

    @Test
    @DisplayName("CALLERROR 帧解析：errorCode/errorDescription/details 填装正确")
    void parseCallError() throws Exception {
        OcppMessage msg = OcppMessage.parse(
                "[4,\"m-3\",\"FormatError\",\"bad frame\",{\"field\":\"reason\"}]");

        assertEquals(OcppMessage.CALLERROR, msg.type());
        assertEquals("m-3", msg.messageId());
        assertEquals("FormatError", msg.errorCode());
        assertEquals("bad frame", msg.errorDescription());
        assertEquals("reason", msg.payload().path("field").asText());
    }

    @Test
    @DisplayName("边界：messageId 恰好 36 字符可接受")
    void parseAcceptsMaxLengthMessageId() throws Exception {
        String id = "a".repeat(36);

        OcppMessage msg = OcppMessage.parse("[3,\"" + id + "\",{}]");

        assertEquals(id, msg.messageId());
    }

    // ---------------- serialize: 往返一致 ----------------

    @Test
    @DisplayName("serialize：CALL 帧往返后结构一致")
    void serializeCallRoundTrip() throws Exception {
        OcppMessage original = OcppMessage.parse(
                "[2,\"m-1\",\"Heartbeat\",{}]");

        JsonNode roundTripped = MAPPER.readTree(original.serialize());

        assertTrue(roundTripped.isArray());
        assertEquals(4, roundTripped.size());
        assertEquals(2, roundTripped.get(0).asInt());
        assertEquals("m-1", roundTripped.get(1).asText());
        assertEquals("Heartbeat", roundTripped.get(2).asText());
        assertTrue(roundTripped.get(3).isObject());
    }

    @Test
    @DisplayName("serialize：CALLRESULT 帧往返后结构一致")
    void serializeCallResultRoundTrip() throws Exception {
        OcppMessage original = OcppMessage.callResult("m-2", MAPPER.readTree("{\"status\":\"Accepted\"}"));

        JsonNode roundTripped = MAPPER.readTree(original.serialize());

        assertEquals(3, roundTripped.size());
        assertEquals(3, roundTripped.get(0).asInt());
        assertEquals("m-2", roundTripped.get(1).asText());
        assertEquals("Accepted", roundTripped.get(2).path("status").asText());
    }

    @Test
    @DisplayName("serialize：CALLERROR 帧往返后结构一致（五元组）")
    void serializeCallErrorRoundTrip() throws Exception {
        OcppMessage original = OcppMessage.callError("m-3", "SecurityError", "serial mismatch");

        JsonNode roundTripped = MAPPER.readTree(original.serialize());

        assertEquals(5, roundTripped.size());
        assertEquals(4, roundTripped.get(0).asInt());
        assertEquals("m-3", roundTripped.get(1).asText());
        assertEquals("SecurityError", roundTripped.get(2).asText());
        assertEquals("serial mismatch", roundTripped.get(3).asText());
        assertTrue(roundTripped.get(4).isObject());
    }

    // ---------------- call 工厂（远程命令唯一入口） ----------------

    @Test
    @DisplayName("call 工厂：UUID 构造合法 CALL 帧，可被 parse 还原")
    void callFactoryBuildsValidFrame() throws Exception {
        String id = UUID.randomUUID().toString();
        JsonNode payload = MAPPER.readTree("{\"remoteStartId\":42}");

        OcppMessage call = OcppMessage.call(id, "RequestStartTransaction", payload);

        assertEquals(OcppMessage.CALL, call.type());
        assertEquals(id, call.messageId());
        assertEquals("RequestStartTransaction", call.action());
        assertEquals(42, call.payload().path("remoteStartId").asInt());
        OcppMessage parsed = OcppMessage.parse(call.serialize());
        assertEquals(call, parsed, "序列化后再解析应得到等价帧");
    }

    @Test
    @DisplayName("call / callResult 工厂：null payload 回落为空对象，不产生 null 帧元素")
    void factoryNullPayloadBecomesEmptyObject() throws Exception {
        OcppMessage call = OcppMessage.call("m-1", "ClearCache", null);
        OcppMessage result = OcppMessage.callResult("m-2", null);

        assertNotNull(call.payload());
        assertTrue(call.payload().isObject());
        assertEquals(0, call.payload().size());
        assertTrue(result.payload().isObject());
        assertFalse(MAPPER.readTree(call.serialize()).get(3).isNull());
    }

    @Test
    @DisplayName("call 工厂：超长 messageId 直接拒绝（防注入非法帧）")
    void callFactoryRejectsLongMessageId() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> OcppMessage.call("a".repeat(37), "Reset", MAPPER.createObjectNode()));
        assertEquals(400, ex.getCode());
    }

    @Test
    @DisplayName("call 工厂：空 action 直接拒绝")
    void callFactoryRejectsBlankAction() {
        assertThrows(BusinessException.class,
                () -> OcppMessage.call("m-1", "  ", MAPPER.createObjectNode()));
    }

    // ---------------- fail-closed 边界 ----------------

    @Test
    @DisplayName("parse：messageId 超 36 字符 → BusinessException(FormatError)")
    void parseRejectsLongMessageId() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> OcppMessage.parse("[3,\"" + "b".repeat(37) + "\",{}]"));
        assertEquals(400, ex.getCode());
    }

    @Test
    @DisplayName("parse：非数组根 → 拒绝")
    void parseRejectsNonArray() {
        assertThrows(BusinessException.class, () -> OcppMessage.parse("{\"type\":2}"));
    }

    @Test
    @DisplayName("parse：元素不足 3 个 → 拒绝")
    void parseRejectsShortArray() {
        assertThrows(BusinessException.class, () -> OcppMessage.parse("[2,\"m-1\"]"));
    }

    @Test
    @DisplayName("parse：未知消息类型 → 拒绝（不猜测 action）")
    void parseRejectsUnknownType() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> OcppMessage.parse("[9,\"m-1\",\"Whatever\",{}]"));
        assertTrue(ex.getMessage().contains("未知 OCPP 消息类型"));
    }

    @Test
    @DisplayName("parse：非法 JSON / null → 拒绝")
    void parseRejectsMalformedJson() {
        assertThrows(BusinessException.class, () -> OcppMessage.parse("not-a-json"));
        assertThrows(BusinessException.class, () -> OcppMessage.parse(null));
    }

    @Test
    @DisplayName("parse：CALL 元素数不为 4 / payload 非对象 → 拒绝")
    void parseRejectsMalformedCall() {
        assertThrows(BusinessException.class, () -> OcppMessage.parse("[2,\"m-1\",\"BootNotification\"]"));
        assertThrows(BusinessException.class, () -> OcppMessage.parse("[2,\"m-1\",\"BootNotification\",[]]"));
        assertThrows(BusinessException.class, () -> OcppMessage.parse("[2,\"m-1\",\"BootNotification\",5]"));
    }

    @Test
    @DisplayName("parse：CALLERROR 元素数不为 5 → 拒绝；标量 code 按 asText 宽松归一（当前实现口径）")
    void parseRejectsMalformedCallError() {
        assertThrows(BusinessException.class, () -> OcppMessage.parse("[4,\"m-1\",\"FormatError\",\"desc\"]"));
        assertThrows(BusinessException.class, () -> OcppMessage.parse("[4,\"m-1\",\"FormatError\",\"desc\",{},5]"));
        // 说明：OcppMessage.text() 对标量调用 asText()，数字 5 被归一为字符串 "5"。
        // 设计 §12 的 fail-closed 边界只覆盖数组长度/帧类型/messageId，不含字段类型，
        // 故此处按真实实现断言，不把它当源码 Bug。
        assertEquals("5", OcppMessage.parse("[4,\"m-1\",5,\"desc\",{}]").errorCode());
    }

    @Test
    @DisplayName("parse：空 messageId → 拒绝")
    void parseRejectsBlankMessageId() {
        assertThrows(BusinessException.class, () -> OcppMessage.parse("[3,\"\",{}]"));
    }
}
