package com.energy.ai.strategy;

import com.energy.ai.strategy.mapper.DispatchStrategyMapper;
import com.energy.ai.strategy.mapper.StrategyModeMapper;
import com.energy.common.observability.BusinessMetrics;
import com.energy.device.entity.DeviceCommandLog;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceCommandLogMapper;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link StrategyExecuteService} 单元测试：参数合并（覆盖优先）、时段命中、
 * dry-run 只写审计日志不触发协议下发。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StrategyExecuteServiceTest {

    @Mock
    private DispatchStrategyMapper strategyMapper;

    @Mock
    private StrategyModeMapper strategyModeMapper;

    @Mock
    private DeviceCommandLogMapper commandLogMapper;

    @Mock
    private ProductTemplateMapper productTemplateMapper;

    @Mock
    private DeviceInstanceMapper deviceInstanceMapper;

    private StrategyExecuteService service;

    private static final String SCHEMA = """
            {"chargeHours":[0,1,2,3],"chargePct":80,"dischargeHours":[19,20],"dischargePct":70}""";

    @BeforeEach
    void setUp() {
        service = new StrategyExecuteService(strategyMapper, strategyModeMapper,
                commandLogMapper, productTemplateMapper, deviceInstanceMapper,
                new ObjectMapper(), new BusinessMetrics(new SimpleMeterRegistry()));
    }

    private static StrategyMode modeDef() {
        StrategyMode m = new StrategyMode();
        m.setCode("STANDARD_ARBITRAGE");
        m.setName("标准套利");
        m.setEnabled(1);
        m.setParamsSchema(SCHEMA);
        return m;
    }

    private static DispatchStrategy activeStrategy(String paramsJson) {
        DispatchStrategy s = new DispatchStrategy();
        s.setId(11L);
        s.setSiteId(1L);
        s.setStrategyType("rule");
        s.setVersionNo(3);
        s.setStatus("active");
        s.setParamsJson(paramsJson);
        return s;
    }

    @Test
    @DisplayName("参数合并：params_json 覆盖 schema 默认值，mode/deviceId 不混入动作参数")
    void should_mergeParamsWithOverridePriority() {
        Map<String, Object> merged = service.mergedParams(modeDef(), activeStrategy(
                "{\"mode\":\"STANDARD_ARBITRAGE\",\"deviceId\":7,\"chargePct\":90}"));

        assertEquals(90, ((Number) merged.get("chargePct")).intValue(), "覆盖值优先");
        assertEquals(70, ((Number) merged.get("dischargePct")).intValue(), "未覆盖键保留默认");
        assertEquals(List.of(0, 1, 2, 3), merged.get("chargeHours"), "未覆盖键保留 schema 默认值");
        assertNull(merged.get("mode"), "mode 是路由元数据不参与动作参数");
        assertNull(merged.get("deviceId"));
    }

    @Test
    @DisplayName("时段命中：谷段 charge、峰段 discharge、其余 idle、无时段参数 null")
    void should_resolveActionByHourWindow() {
        Map<String, Object> params = service.mergedParams(modeDef(), activeStrategy(
                "{\"mode\":\"STANDARD_ARBITRAGE\"}"));

        StrategyExecuteService.ResolvedAction valley =
                StrategyExecuteService.resolveAction("STANDARD_ARBITRAGE", params, 2);
        assertEquals("charge", valley.action());
        assertEquals(80, valley.powerPct());

        StrategyExecuteService.ResolvedAction peak =
                StrategyExecuteService.resolveAction("STANDARD_ARBITRAGE", params, 19);
        assertEquals("discharge", peak.action());
        assertEquals(70, peak.powerPct());

        StrategyExecuteService.ResolvedAction flat =
                StrategyExecuteService.resolveAction("STANDARD_ARBITRAGE", params, 12);
        assertEquals("idle", flat.action());
        assertEquals(0, flat.powerPct());

        Map<String, Object> noHours = Map.of("minSocPct", 50);
        assertNull(StrategyExecuteService.resolveAction("BACKUP_POWER", noHours, 12),
                "无时段参数的模式不产出动作");
    }

    @Test
    @DisplayName("dry-run：写 result=dryRun 审计日志，不经协议层/网关真实下发")
    void should_writeDryRunLog_withoutProtocolDispatch() {
        when(strategyModeMapper.selectOne(any())).thenReturn(modeDef());
        ProductTemplate template = new ProductTemplate();
        template.setId(100L);
        when(productTemplateMapper.selectList(any())).thenReturn(List.of(template));
        DeviceInstance pcs = new DeviceInstance();
        pcs.setId(5L);
        pcs.setTenantId(1L);
        pcs.setSiteId(1L);
        pcs.setProductId(100L);
        when(deviceInstanceMapper.selectList(any())).thenReturn(List.of(pcs));

        // 本类不注入 ProtocolRegistry/MqttOutboundGateway/DeviceCommandService，
        // 结构上不存在真实下发通道；此处仅校验审计日志内容与 dryRun 标记
        service.executeOne(activeStrategy("{\"mode\":\"STANDARD_ARBITRAGE\"}"), 2);

        ArgumentCaptor<DeviceCommandLog> captor = ArgumentCaptor.forClass(DeviceCommandLog.class);
        verify(commandLogMapper).insert(captor.capture());
        DeviceCommandLog log = captor.getValue();
        assertEquals("dryRun", log.getResult());
        assertEquals(5L, log.getDeviceId());
        assertEquals("strategy.execute", log.getFunctionCode());
        assertTrue(log.getParams().contains("\"dryRun\":true"), "params 应含 dryRun 标记");
        assertTrue(log.getParams().contains("\"action\":\"charge\""));
        assertTrue(log.getParams().contains("\"strategyId\":11"));
    }

    @Test
    @DisplayName("RL 策略与停用模式跳过，不写命令日志")
    void should_skipRlAndUnknownMode() {
        DispatchStrategy rl = activeStrategy("{\"mode\":\"RL_POLICY\"}");
        rl.setStrategyType("rl");
        service.executeOne(rl, 2);
        verify(commandLogMapper, never()).insert(any(DeviceCommandLog.class));

        when(strategyModeMapper.selectOne(any())).thenReturn(null);
        service.executeOne(activeStrategy("{\"mode\":\"GONE_MODE\"}"), 2);
        verify(commandLogMapper, never()).insert(any(DeviceCommandLog.class));
    }

    @Test
    @DisplayName("离线评估复用的执行视角：返回模式与合并参数；RL/缺 mode/停用模式与 executeOne 一样不可执行")
    void should_exposeExecutableParams_sameRulesAsExecuteOne() {
        when(strategyModeMapper.selectOne(any())).thenReturn(modeDef());
        StrategyExecuteService.Executable exec = service.executable(activeStrategy(
                "{\"mode\":\"STANDARD_ARBITRAGE\",\"deviceId\":7,\"dischargePct\":60}"));
        assertEquals("STANDARD_ARBITRAGE", exec.mode());
        assertEquals(List.of(0, 1, 2, 3), exec.params().get("chargeHours"), "模式默认时段");
        assertEquals(60, ((Number) exec.params().get("dischargePct")).intValue(), "策略参数覆盖");

        DispatchStrategy rl = activeStrategy("{\"mode\":\"STANDARD_ARBITRAGE\"}");
        rl.setStrategyType("rl");
        assertNull(service.executable(rl));
        assertNull(service.executable(activeStrategy("{\"chargeHours\":[0]}")), "缺 mode 执行引擎会跳过");
        when(strategyModeMapper.selectOne(any())).thenReturn(null);
        assertNull(service.executable(activeStrategy("{\"mode\":\"GONE_MODE\"}")));
    }

    @Test
    @DisplayName("开关关闭时定时入口直接返回，不查策略")
    void should_noop_when_disabled() {
        ReflectionTestUtils.setField(service, "executeEnabled", false);
        service.executeOnce();
        verify(strategyMapper, never()).selectList(any());
    }
}
