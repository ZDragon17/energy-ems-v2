package com.energy.integration;

import com.energy.common.exception.BusinessException;
import com.energy.device.thingmodel.RegisterMapCache;
import com.energy.device.thingmodel.ThingModelService;
import com.energy.device.thingmodel.ThingModelVersion;
import com.energy.device.thingmodel.ThingRegisterMap;
import com.energy.iot.protocol.DeviceContext;
import com.energy.iot.protocol.ModbusRtuCodec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M2.2 物模型回归：结构校验 / 兼容性检查（删除属性须 force）/ 版本快照单调递增 /
 * 寄存器映射驱动 Modbus 解码（映射指标名+缩放生效，无映射回落占位表）。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ThingModelIT extends AbstractIT {

    @Autowired
    private ThingModelService thingModelService;

    @Autowired
    private RegisterMapCache registerMapCache;

    @Autowired
    private ModbusRtuCodec modbusCodec;

    /**
     * 校验：非 JSON / 空模型 / 属性缺字段 全部拒绝，合法模型通过。
     */
    @Test
    void structureValidation() {
        assertThrows(BusinessException.class, () -> thingModelService.validate("not-json"));
        assertThrows(BusinessException.class, () -> thingModelService.validate("{}"),
                "无任何区块应拒绝");
        assertThrows(BusinessException.class,
                () -> thingModelService.validate("{\"properties\":[{\"metric\":\"a\"}]}"),
                "property 缺 name/dataType 应拒绝");
        assertNotNull(thingModelService.validate(
                "{\"properties\":[{\"metric\":\"a\",\"name\":\"A\",\"dataType\":\"double\"}]}"));
    }

    /**
     * 发布：版本单调递增、快照幂等可查；删除既有属性须显式 force。
     */
    @Test
    void publishVersionsAndCompatCheck() {
        Long productId = anyProductId();
        String v1 = "{\"properties\":["
                + "{\"metric\":\"activePower\",\"name\":\"有功功率\",\"dataType\":\"double\"},"
                + "{\"metric\":\"soc\",\"name\":\"SOC\",\"dataType\":\"double\"}]}";
        ThingModelVersion first = thingModelService.publish(productId, v1, false);
        assertEquals(1, first.getVersionNo());

        // 新增属性：兼容发布
        String v2 = "{\"properties\":["
                + "{\"metric\":\"activePower\",\"name\":\"有功功率\",\"dataType\":\"double\"},"
                + "{\"metric\":\"soc\",\"name\":\"SOC\",\"dataType\":\"double\"},"
                + "{\"metric\":\"temperature\",\"name\":\"温度\",\"dataType\":\"double\"}]}";
        ThingModelVersion second = thingModelService.publish(productId, v2, false);
        assertEquals(2, second.getVersionNo());
        assertEquals(2, thingModelService.versions(productId).size());

        // 删除 soc 属性：不兼容，默认拒绝
        String v3Removed = "{\"properties\":["
                + "{\"metric\":\"activePower\",\"name\":\"有功功率\",\"dataType\":\"double\"},"
                + "{\"metric\":\"temperature\",\"name\":\"温度\",\"dataType\":\"double\"}]}";
        assertThrows(BusinessException.class, () -> thingModelService.publish(productId, v3Removed, false),
                "删除既有属性必须 force");
        // force 发布成功且留不兼容说明
        ThingModelVersion v3 = thingModelService.publish(productId, v3Removed, true);
        assertEquals(3, v3.getVersionNo());
        assertTrue(v3.getCompatNote().contains("soc"), "不兼容项应记录在 compat_note");
        // 发布内容应同事务回写产品模板草稿（前端草稿读 thing_model_json）
        Boolean draftSynced = jdbcTemplate.queryForObject(
                "SELECT thing_model_json = ?::jsonb FROM product_template WHERE id = ?",
                Boolean.class, v3Removed, productId);
        assertTrue(Boolean.TRUE.equals(draftSynced), "发布后应回写 product_template.thing_model_json");
    }

    /**
     * 寄存器映射：保存 → 驱动 Modbus 解码（指标名/缩放按映射生效）→ 编码取映射地址。
     */
    @Test
    void registerMapDrivesCodec() {
        Long productId = anyProductId();
        List<ThingRegisterMap> maps = new ArrayList<>();
        maps.add(mapOf(productId, "activePower", 40101, 0)); // scale=0：下发写寄存器要求映射 scale=0（encode 契约）
        maps.add(mapOf(productId, "batteryTemp", 40103, 1));
        thingModelService.saveRegisterMap(productId, maps);
        registerMapCache.evict(productId);

        // 构造 2 寄存器（4 字节）响应帧：activePower scale=0 → 4000.0 原值、batteryTemp scale=1 → 25.5
        byte[] body = new byte[5];
        body[0] = 1;      // 从站地址
        body[1] = 0x03;   // 功能码
        body[2] = 4;      // 字节数
        body[3] = 0x0F;   // 4000 高字节（0x0FA0=4000）
        body[4] = (byte) 0xA0;
        // 再补 255 + CRC：直接组 7 字节数据体
        byte[] data = new byte[7];
        data[0] = 1;
        data[1] = 0x03;
        data[2] = 4;
        data[3] = 0x0F;
        data[4] = (byte) 0xA0;
        data[5] = 0x00;
        data[6] = (byte) 0xFF;
        byte[] frame = withCrc(data);

        var frames = modbusCodec.decode(frame,
                DeviceContext.of("SN-REG", "modbus", null, null, productId));
        assertEquals(2, frames.size());
        assertEquals("activePower", frames.get(0).metric(), "映射指标名应生效");
        assertEquals(0, new java.math.BigDecimal("4000.0").compareTo(frames.get(0).value()),
                "scale=0 映射原值应生效");
        assertEquals("batteryTemp", frames.get(1).metric());
        assertEquals(0, new java.math.BigDecimal("25.5").compareTo(frames.get(1).value()));

        // 编码：functionCode 命中映射地址 40101；映射表按 Modbus 惯例登记 4xxxx 编号，
        // 线上 PDU 携带 0 基址地址（toPduAddress：40101 → 100），符合标准语义
        byte[] cmd = modbusCodec.encode(new com.energy.device.dto.CommandFrame(
                "SN-REG", "activePower", java.util.Map.of("value", 300), null, productId));
        int addr = ((cmd[2] & 0xFF) << 8) | (cmd[3] & 0xFF);
        assertEquals(40101 - 40001, addr, "编码地址应取映射表并按 4xxxx 惯例转 PDU 0 基址");
        assertTrue(modbusCodec.validate(cmd), "命令帧 CRC 自洽");

        // 清理映射，防污染其他用例
        jdbcTemplate.update("DELETE FROM thing_register_map WHERE product_id = ?", productId);
        registerMapCache.evict(productId);
    }

    private ThingRegisterMap mapOf(Long productId, String metric, int addr, int scale) {
        ThingRegisterMap m = new ThingRegisterMap();
        m.setProductId(productId);
        m.setMetric(metric);
        m.setRegisterAddr(addr);
        m.setScale(scale);
        return m;
    }

    private Long anyProductId() {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM product_template ORDER BY id LIMIT 1", Long.class);
    }

    /** 追加 Modbus CRC-16（低字节在前） */
    private byte[] withCrc(byte[] data) {
        int crc = 0xFFFF;
        for (byte b : data) {
            crc ^= b & 0xFF;
            for (int i = 0; i < 8; i++) {
                crc = (crc & 1) != 0 ? (crc >> 1) ^ 0xA001 : crc >> 1;
            }
        }
        byte[] frame = new byte[data.length + 2];
        System.arraycopy(data, 0, frame, 0, data.length);
        frame[data.length] = (byte) (crc & 0xFF);
        frame[data.length + 1] = (byte) (crc >> 8);
        return frame;
    }
}
