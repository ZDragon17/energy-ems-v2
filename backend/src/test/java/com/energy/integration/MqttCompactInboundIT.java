package com.energy.integration;

import com.energy.device.thingmodel.ThingModelService;
import com.energy.iot.mqtt.TelemetryInboundHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.integration.mqtt.support.MqttHeaders;
import org.springframework.messaging.support.MessageBuilder;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端：设备端 gzip + 紧凑短码报文 → MQTT 入站解压 → 物模型短码还原 → 落库。
 * 与 simulators/mqtt_compact/device_publisher.py 的线上格式逐字段一致。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class MqttCompactInboundIT extends AbstractIT {

    private static final String SN = "COMPACT-IT-001";
    private static final String METRIC = "compactProbe";

    @Autowired
    private TelemetryInboundHandler inboundHandler;

    @Autowired
    private ThingModelService thingModelService;

    @Test
    void gzipCompactFramePersistsWithShortCodeResolved() throws Exception {
        jdbcTemplate.update("INSERT INTO product_template "
                        + "(tenant_id, category, name, manufacturer, model, status) "
                        + "VALUES (1, 'inverter', 'Compact IT product', 'Test', 'V90', 1)");
        Long productId = jdbcTemplate.queryForObject(
                "SELECT id FROM product_template WHERE name='Compact IT product' ORDER BY id DESC LIMIT 1",
                Long.class);
        jdbcTemplate.update("INSERT INTO device_instance "
                        + "(tenant_id, site_id, product_id, sn, name, protocol, status) "
                        + "VALUES (1, 200, ?, ?, 'compact sim', 'mqtt', 'online')",
                productId, SN);

        thingModelService.publish(productId, "{\"properties\":[{\"metric\":\"" + METRIC
                + "\",\"name\":\"probe\",\"dataType\":\"double\",\"code\":\"CP\"}]}", false);

        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn=? AND metric=?", SN, METRIC);
        byte[] raw = "[[\"CP\",12.34]]".getBytes(StandardCharsets.UTF_8);
        byte[] wire = gzip(raw);
        inboundHandler.handleMessage(MessageBuilder.withPayload(wire)
                .setHeader(MqttHeaders.RECEIVED_TOPIC, "energy/" + SN + "/telemetry/0/gz")
                .build());

        for (int i = 0; i < 20; i++) {
            Integer n = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM device_telemetry WHERE device_sn=? AND metric=?",
                    Integer.class, SN, METRIC);
            if (n != null && n > 0) {
                Double value = jdbcTemplate.queryForObject(
                        "SELECT MAX(value) FROM device_telemetry WHERE device_sn=? AND metric=?",
                        Double.class, SN, METRIC);
                assertEquals(12.34, value, 0.0001);
                assertTrue(wire.length > 0);
                return;
            }
            Thread.sleep(200);
        }
        throw new AssertionError("gzip 紧凑帧未在 4s 内落库");
    }

    private static byte[] gzip(byte[] raw) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gos = new GZIPOutputStream(out)) {
            gos.write(raw);
        }
        return out.toByteArray();
    }
}
