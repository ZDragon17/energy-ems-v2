package com.energy.integration;

import com.energy.device.dto.CommandRequest;
import com.energy.device.service.DeviceCommandService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Exercises the command publisher, simulated device and ACK subscriber on a disposable broker. */
@EnabledIfEnvironmentVariable(named = "CLOSURE_MQTT_BROKER", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "mqtt.enabled=true", "mqtt.command-ack-enabled=true", "mqtt.share-group=",
        "mqtt.username=", "mqtt.password=", "energy.bus.enabled=false",
        "energy.simulator.enabled=false", "energy.simulator.respond-commands=true",
        "energy.simulator.mqtt-publish=true", "energy.command.ack-timeout-scan-enabled=false"
})
@ActiveProfiles("it")
// Keep this context alive while later tests use the Redis DAO registered by Sa-Token.
class SimulatorCommandBrokerIT extends AbstractIT {
    private static final String SN = "it-ack-" + UUID.randomUUID();

    @Autowired
    private DeviceCommandService commands;

    @DynamicPropertySource
    static void mqttProperties(DynamicPropertyRegistry registry) {
        String broker = System.getenv("CLOSURE_MQTT_BROKER");
        if (broker == null || !broker.matches("tcp://127\\.0\\.0\\.1:[0-9]+")) {
            throw new IllegalArgumentException("CLOSURE_MQTT_BROKER requires a disposable loopback broker");
        }
        registry.add("mqtt.broker", () -> broker);
        registry.add("mqtt.client-id", () -> SN);
        registry.add("energy.simulator.command-proxy-sns", () -> SN);
    }

    @Test
    void mqttCommandEndsInSuccessAfterSimulatedDeviceAck() throws InterruptedException {
        Long siteId = null;
        Long productId = null;
        Long deviceId = null;
        try {
            siteId = jdbcTemplate.queryForObject(
                    "INSERT INTO site(tenant_id, name, type) VALUES (1, ?, 'factory') RETURNING id", Long.class, SN);
            productId = jdbcTemplate.queryForObject(
                    "INSERT INTO product_template(tenant_id, name, category) VALUES (1, ?, 'meter') RETURNING id",
                    Long.class, SN);
            deviceId = jdbcTemplate.queryForObject("""
                    INSERT INTO device_instance(tenant_id, site_id, product_id, sn, name, protocol, status)
                    VALUES (1, ?, ?, ?, ?, 'mqtt', 'online') RETURNING id
                    """, Long.class, siteId, productId, SN, SN);

            CommandRequest request = new CommandRequest();
            request.setFunctionCode("setChargePower");
            request.setParams("{\"power\":10}");
            Long logId = commands.sendCommand(deviceId, request);

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            String state;
            do {
                state = jdbcTemplate.queryForObject("SELECT result FROM device_command_log WHERE id = ?", String.class, logId);
                if (!"pending".equals(state)) break;
                Thread.sleep(50);
            } while (System.nanoTime() < deadline);

            assertEquals("success", state);
            assertNotNull(jdbcTemplate.queryForMap("SELECT ack_time FROM device_command_log WHERE id = ?", logId)
                    .get("ack_time"));
        } finally {
            if (deviceId != null) {
                jdbcTemplate.update("DELETE FROM device_command_log WHERE device_id = ?", deviceId);
                jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", deviceId);
            }
            if (productId != null) jdbcTemplate.update("DELETE FROM product_template WHERE id = ?", productId);
            if (siteId != null) jdbcTemplate.update("DELETE FROM site WHERE id = ?", siteId);
        }
    }
}
