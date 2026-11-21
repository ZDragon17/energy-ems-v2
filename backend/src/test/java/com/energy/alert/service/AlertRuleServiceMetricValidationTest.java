package com.energy.alert.service;

import com.energy.alert.entity.AlertRule;
import com.energy.alert.mapper.AlertRuleMapper;
import com.energy.common.support.ClusterSignals;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * {@link AlertRuleService} 指标数据源判定与列表标注单测（复审 P1-11）。
 *
 * <p>口径：判定不拒绝——「设备先建、规则先配、遥测后报」是合法交付流，无来源由
 * create/update 打 warn、list 标注 metricSourced=false（前端「可能永不触发」提示）。
 * 覆盖：无设备放行（按有来源）、遥测命中、物模型属性命中、寄存器映射命中、
 * 三处全无时返回 false、空 metric 直接视为有来源、列表批量标注。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AlertRuleServiceMetricValidationTest {

    @Mock
    private AlertRuleMapper alertRuleMapper;

    @Mock
    private AlertDedupService alertDedupService;

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private ClusterSignals clusterSignals;

    @InjectMocks
    private AlertRuleService service;

    @SuppressWarnings("unchecked")
    private Boolean invoke(Long siteId, Long deviceId, String metric) {
        return (Boolean) ReflectionTestUtils.invokeMethod(service, "metricHasSource",
                siteId, deviceId, metric);
    }

    private void stubDeviceCount(long count) {
        when(jdbcTemplate.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(count);
    }

    private void stubTelemetry(List<Integer> rows) {
        when(jdbcTemplate.queryForList(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(rows);
    }

    private void stubProductIds(List<Long> ids) {
        when(jdbcTemplate.queryForList(anyString(), eq(Long.class), any(Object[].class))).thenReturn(ids);
    }

    private void stubStringQueries(List<String> first, List<String> second) {
        // 物模型 JSON（product_template.thing_model_json）与寄存器映射共用 String 返回签名，
        // 按调用顺序分别返回
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), any(Object[].class)))
                .thenReturn(first, second);
    }

    @Test
    @DisplayName("目标范围无设备：按有来源放行（规则可先于设备接入配置）")
    void should_treatAsSourced_when_scopeHasNoDevice() {
        stubDeviceCount(0L);

        assertTrue(invoke(1L, null, "powerKw"));
    }

    @Test
    @DisplayName("近 30 天遥测历史命中：有来源")
    void should_sourced_when_telemetryHistoryHasMetric() {
        stubDeviceCount(2L);
        stubTelemetry(List.of(1));

        assertTrue(invoke(1L, null, "soc"));
    }

    @Test
    @DisplayName("物模型属性声明该指标：有来源")
    void should_sourced_when_thingModelDeclaresMetric() {
        stubDeviceCount(2L);
        stubTelemetry(List.of());
        stubProductIds(List.of(5L));
        stubStringQueries(
                List.of("{\"properties\":[{\"metric\":\"cellTemp\",\"name\":\"电芯温度\"}]}"),
                List.of());

        assertTrue(invoke(1L, null, "cellTemp"));
    }

    @Test
    @DisplayName("寄存器映射声明该指标：有来源")
    void should_sourced_when_registerMapDeclaresMetric() {
        stubDeviceCount(2L);
        stubTelemetry(List.of());
        stubProductIds(List.of(5L));
        stubStringQueries(List.of(), List.of("soc"));

        assertTrue(invoke(1L, null, "soc"));
    }

    @Test
    @DisplayName("遥测/物模型/寄存器三处全无：无来源（false → 列表标注 + warn，不拒绝）")
    void should_notSourced_when_metricHasNoDataSource() {
        stubDeviceCount(2L);
        stubTelemetry(List.of());
        stubProductIds(List.of(5L));
        stubStringQueries(List.of(), List.of());

        assertFalse(invoke(1L, null, "powerKw"));
    }

    @Test
    @DisplayName("空 metric：直接视为有来源（非空校验由 validate 把守）")
    void should_treatAsSourced_when_metricBlank() {
        stubDeviceCount(2L);
        stubTelemetry(List.of());

        assertTrue(invoke(1L, null, null));
        assertTrue(invoke(1L, null, " "));
    }

    @Test
    @DisplayName("annotateMetricSourced：遥测命中的指标翻正、未命中标注 false")
    void annotate_should_flagPerMetric() {
        // String 签名按调用序：①遥测 distinct metric ②寄存器映射 ③物模型 JSON
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), any(Object[].class)))
                .thenReturn(List.of("soc"), List.of(), List.of());
        when(jdbcTemplate.queryForList(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(List.of(5L));

        AlertRule a = rule("soc");
        AlertRule b = rule("bogusMetric");
        ReflectionTestUtils.invokeMethod(service, "annotateMetricSourced", List.of(a, b));

        assertEquals(Boolean.TRUE, a.getMetricSourced());
        assertEquals(Boolean.FALSE, b.getMetricSourced());
    }

    @Test
    @DisplayName("annotateMetricSourced 查询异常：置 null（前端不显示提示，不阻断列表）")
    void annotate_should_nullOut_when_queryFails() {
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), any(Object[].class)))
                .thenThrow(new RuntimeException("db down"));

        AlertRule a = rule("soc");
        ReflectionTestUtils.invokeMethod(service, "annotateMetricSourced", List.of(a));

        assertNull(a.getMetricSourced());
    }

    private AlertRule rule(String metric) {
        AlertRule r = new AlertRule();
        r.setMetric(metric);
        r.setTenantId(1L);
        return r;
    }
}
