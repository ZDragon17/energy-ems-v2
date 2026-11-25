package com.energy.integration;

import com.energy.iot.mqtt.TelemetryInboundHandler;
import com.energy.iot.protocol.ProtocolRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.integration.support.MessageBuilder;
import org.springframework.messaging.Message;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.HexFormat;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SunSpec 原生解码端到端：SPI 注册 → MQTT 入站（4 段 topic 携带起始地址）
 * → SunSpecCodec 模型链自发现 + 动态 SF → TelemetryService → 真实落库。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SunSpecSpiIT extends AbstractIT {

    private static final String SN = "SUNSPEC-IT-001";
    private static final long PRODUCT_ID = 990168L;

    @Autowired
    private ProtocolRegistry protocolRegistry;

    @Autowired
    private TelemetryInboundHandler inboundHandler;

    @Test
    void sunSpecCodecIsRegisteredBySpi() {
        assertTrue(protocolRegistry.find("sunspec").isPresent());
        assertEquals("sunspec", protocolRegistry.mustGet("sunspec").protocolCode());
        assertTrue(protocolRegistry.mustGet("sunspec").version().startsWith("sunspec"));
    }

    @Test
    void inboundRealFrameIsDecodedAndPersisted() throws Exception {
        Properties frames = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/sunspec/test-frames.txt")) {
            assertNotNull(in);
            frames.load(in);
        }
        byte[] payload = HexFormat.of().parseHex(frames.getProperty("NORMAL"));

        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", SN);
        jdbcTemplate.update("DELETE FROM device_instance WHERE sn = ?", SN);
        jdbcTemplate.update("DELETE FROM product_template WHERE id = ?", PRODUCT_ID);
        jdbcTemplate.update("INSERT INTO product_template (id, tenant_id, category, name, manufacturer, model, status) "
                        + "VALUES (?, 1, 'inverter', 'SunSpec IT', 'SunSpec', '103', 1)",
                PRODUCT_ID);
        jdbcTemplate.update("INSERT INTO device_instance (tenant_id, site_id, product_id, sn, name, protocol, status) "
                        + "VALUES (1, 200, ?, ?, 'SunSpec IT device', 'sunspec', 'online')",
                PRODUCT_ID, SN);

        try {
            Message<byte[]> msg = MessageBuilder.withPayload(payload)
                    .setHeader("mqtt_receivedTopic", "energy/" + SN + "/telemetry/0")
                    .build();
            inboundHandler.handleMessage(msg);

            boolean persisted = false;
            for (int i = 0; i < 20; i++) {
                Integer n = jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM device_telemetry WHERE device_sn = ?",
                        Integer.class, SN);
                if (n != null && n >= 6) {
                    persisted = true;
                    break;
                }
                Thread.sleep(200);
            }
            assertTrue(persisted, "SunSpec 帧经协议路由后未在 4s 内落库");

            BigDecimal active = jdbcTemplate.queryForObject(
                    "SELECT value FROM device_telemetry WHERE device_sn = ? AND metric = 'activePower' "
                            + "ORDER BY time DESC LIMIT 1", BigDecimal.class, SN);
            BigDecimal total = jdbcTemplate.queryForObject(
                    "SELECT value FROM device_telemetry WHERE device_sn = ? AND metric = 'totalYield' "
                            + "ORDER BY time DESC LIMIT 1", BigDecimal.class, SN);
            assertEquals(0, new BigDecimal("8560").compareTo(active));
            assertEquals(0, new BigDecimal("18436.0000").compareTo(total));
        } finally {
            jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", SN);
            jdbcTemplate.update("DELETE FROM device_instance WHERE sn = ?", SN);
            jdbcTemplate.update("DELETE FROM product_template WHERE id = ?", PRODUCT_ID);
        }
    }
}
