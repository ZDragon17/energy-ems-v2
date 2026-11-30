package com.energy.enterprise.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 领域模型覆盖门禁：把九类常规云上 EMS 缺口与 V96 字典源码绑定，
 * 后续删字典条目会直接失败，避免"文档说覆盖、代码已退化"。
 */
class DomainTypeCatalogGuardTest {

    private static final Path MIGRATION = Path.of("src/main/resources/db/migration/V96__enterprise_domain_models.sql");

    private static final Set<String> REQUIRED_DOMAINS = Set.of(
            "asset", "market", "finance", "control", "ota", "data_quality", "energy", "ai", "integration");

    @Test
    @DisplayName("九类领域全部登记，且每类至少有 object/relation/rule/event 中的条目")
    void allDomainsRegistered() throws Exception {
        assertTrue(Files.isRegularFile(MIGRATION), "V96 领域模型迁移缺失");
        String sql = Files.readString(MIGRATION);
        Matcher matcher = Pattern.compile("\\('([a-z_]+)',\\s*'(object|relation|rule|event)',\\s*'([a-z_]+)'")
                .matcher(sql);
        java.util.Map<String, java.util.Set<String>> byDomain = new java.util.HashMap<>();
        while (matcher.find()) {
            byDomain.computeIfAbsent(matcher.group(1), ignored -> new java.util.HashSet<>()).add(matcher.group(2));
        }
        assertEquals(REQUIRED_DOMAINS, byDomain.keySet(), "领域字典必须恰好覆盖九类缺口");
        for (String domain : REQUIRED_DOMAINS) {
            assertTrue(!byDomain.get(domain).isEmpty(), domain + " 没有任何类型条目");
        }
    }

    @Test
    @DisplayName("关键领域类型逐项存在：变压器/母线/辅助服务/应收应付/联锁/灰度/漂移/实验/外部系统")
    void keyTypesPresent() throws Exception {
        String sql = Files.readString(MIGRATION);
        List<String> required = List.of(
                "'transformer'", "'breaker'", "'busbar'", "'storage_cluster'", "'pcs'", "'bms'", "'thermal_node'",
                "'ancillary_service'", "'capacity_market'", "'iso_protocol'", "'baseline_method'",
                "'receivable'", "'payable'", "'gl_account'", "'gl_entry'", "'red_invoice'",
                "'interlock'", "'device_capability'", "'batch_plan'", "'rollback'",
                "'firmware'", "'rollout_window'", "'download_step'", "'auto_rollback'",
                "'sensor_drift'", "'calibration'", "'interpolation'", "'backfill'",
                "'enthalpy'", "'network_loss'", "'equipment_efficiency'", "'energy_balance'",
                "'feature_set'", "'training_run'", "'inference_service'", "'experiment'", "'data_feedback'",
                "'erp'", "'scada'", "'grid_dispatch'", "'aggregator'", "'external_service'");
        String missing = required.stream().filter(type -> !sql.contains(type)).collect(Collectors.joining(", "));
        assertTrue(missing.isBlank(), "关键领域类型缺失: " + missing);
    }
}
