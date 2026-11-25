package com.energy.integration;

import com.energy.common.exception.BusinessException;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.thingmodel.ThingModelImportRequest;
import com.energy.device.thingmodel.ThingModelService;
import com.energy.device.thingmodel.ThingModelVersion;
import com.energy.device.thingmodel.ThingPointMapFacade;
import com.energy.device.thingmodel.ThingRegisterMap;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V90 物模型版本化回归：映射随版本快照、历史版本可回看、
 * 同类产品派生、一键导入一致性门槛、短码门面。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ThingModelVersioningIT extends AbstractIT {

    @Autowired
    private ThingModelService thingModelService;

    @Autowired
    private ThingPointMapFacade pointMapFacade;

    @Test
    void migrationAddsVersionColumnsAndUniqueIndexes() {
        assertTrue(Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM information_schema.columns "
                        + "WHERE table_name='thing_register_map' AND column_name='version_no')",
                Boolean.class)));
        assertTrue(Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM pg_indexes WHERE indexname='uk_thing_register_map_version_metric')",
                Boolean.class)));
        assertTrue(Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM information_schema.columns "
                        + "WHERE table_name='sunspec_point_map' AND column_name='version_no')",
                Boolean.class)));
    }

    @Test
    void publishSnapshotsCurrentMappingIntoNewVersion() {
        Long productId = createProduct("V90 snapshot parent");
        String v1 = modelJson("activePower", true);
        thingModelService.publish(productId, v1, false);
        List<ThingRegisterMap> maps = new ArrayList<>();
        maps.add(mapOf("activePower", 40101, 1));
        thingModelService.saveRegisterMap(productId, maps);

        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT version_no FROM thing_register_map WHERE product_id=? LIMIT 1", Integer.class, productId));

        String v2 = modelJson("activePower", true);
        thingModelService.publish(productId, v2, false);
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT MAX(version_no) FROM thing_register_map WHERE product_id=?", Integer.class, productId));
        assertEquals(1, thingModelService.registerMapOf(productId).size(), "当前版本映射应可见");
        assertEquals(40101, thingModelService.registerMapOf(productId).get(0).getRegisterAddr());

        // 改当前版本映射：v1 保持不动，v2 变更
        List<ThingRegisterMap> changed = new ArrayList<>();
        changed.add(mapOf("activePower", 40201, 2));
        thingModelService.saveRegisterMap(productId, changed);
        assertEquals(40101, jdbcTemplate.queryForObject(
                "SELECT register_addr FROM thing_register_map WHERE product_id=? AND version_no=1",
                Integer.class, productId));
        assertEquals(40201, jdbcTemplate.queryForObject(
                "SELECT register_addr FROM thing_register_map WHERE product_id=? AND version_no=2",
                Integer.class, productId));
        assertEquals(40201, thingModelService.registerMapOf(productId).get(0).getRegisterAddr());
        assertEquals(40101, thingModelService.registerMapOf(productId, 1).get(0).getRegisterAddr());
    }

    @Test
    void deriveCopiesModelAndMappingsFromParentVersion() {
        Long parent = createProduct("V90 derive parent");
        thingModelService.publish(parent, modelJson("activePower", true), false);
        List<ThingRegisterMap> maps = new ArrayList<>();
        maps.add(mapOf("activePower", 40101, 1));
        thingModelService.saveRegisterMap(parent, maps);

        ProductTemplate child = thingModelService.derive(parent, 1, "V90 derived child", "Huawei", "Derived-1");
        assertNotNull(child.getId());
        assertEquals(parent, child.getParentId());
        assertEquals(1, child.getSourceVersionNo());
        assertEquals("Derived-1", child.getModel());

        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM thing_model_version WHERE product_id=? AND version_no=1",
                Integer.class, child.getId()));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM thing_register_map WHERE product_id=? AND version_no=1",
                Integer.class, child.getId()));
        assertEquals(40101, thingModelService.registerMapOf(child.getId()).get(0).getRegisterAddr());
    }

    @Test
    void importChecksConsistencyAndPublishesAsNewVersion() {
        Long productId = createProduct("V90 import product");
        ThingModelImportRequest req = new ThingModelImportRequest();
        // 缺 code 短码 + 未配置映射 → 一致性校验拦截
        req.setModelJson("{\"properties\":[{\"metric\":\"activePower\",\"name\":\"P\",\"dataType\":\"double\"}]}");
        req.setRegisterMaps(List.of(mapOf("activePower", 40101, 1)));
        BusinessException e = assertThrows(BusinessException.class,
                () -> thingModelService.importModel(productId, req));
        assertTrue(e.getMessage().contains("一致性校验"), e.getMessage());

        // force 通过并落库
        req.setForce(true);
        ThingModelVersion version = thingModelService.importModel(productId, req);
        assertEquals(1, version.getVersionNo());
        assertEquals(40101, thingModelService.registerMapOf(productId).get(0).getRegisterAddr());
    }

    @Test
    void shortCodeFacadeResolvesMetricFromPublishedModel() {
        Long productId = createProduct("V90 short code product");
        thingModelService.publish(productId, modelJson("activePower", true), false);
        Map<String, String> codes = pointMapFacade.shortCodeMap(productId);
        assertEquals("activePower", codes.get("P"));
        assertEquals("activePower", pointMapFacade.metricOf(productId, "P"));
        assertEquals(null, pointMapFacade.metricOf(productId, "NOPE"));
        pointMapFacade.evict(productId);
        assertFalse(pointMapFacade.shortCodeMap(productId).isEmpty());
    }

    private Long createProduct(String name) {
        jdbcTemplate.update("INSERT INTO product_template "
                        + "(tenant_id, category, name, manufacturer, model, status) "
                        + "VALUES (1, 'inverter', ?, 'Test', 'V90', 1)",
                name);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM product_template WHERE name=? ORDER BY id DESC LIMIT 1", Long.class, name);
    }

    /** code=P，metric 可指定 */
    private String modelJson(String metric, boolean withCode) {
        String code = withCode ? ",\"code\":\"P\"" : "";
        return "{\"properties\":[{\"metric\":\"" + metric + "\",\"name\":\"P\","
                + "\"dataType\":\"double\"" + code + "}]}";
    }

    private ThingRegisterMap mapOf(String metric, int addr, int scale) {
        ThingRegisterMap m = new ThingRegisterMap();
        m.setProductId(0L);
        m.setMetric(metric);
        m.setRegisterAddr(addr);
        m.setScale(scale);
        return m;
    }
}
