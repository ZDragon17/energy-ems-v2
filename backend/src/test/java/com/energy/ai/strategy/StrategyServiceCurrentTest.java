package com.energy.ai.strategy;

import com.energy.ai.strategy.mapper.DispatchStrategyMapper;
import com.energy.ai.strategy.mapper.StrategyEvaluationMapper;
import com.energy.ai.strategy.mapper.StrategyModeMapper;
import com.energy.common.exception.BusinessException;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.service.DeviceInstanceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link StrategyService#currentForDevice} 回显单元测试：active 策略字段映射、
 * 无 active 返回 null、设备不存在 404。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StrategyServiceCurrentTest {

    @Mock
    private DispatchStrategyMapper strategyMapper;

    @Mock
    private StrategyEvaluationMapper evaluationMapper;

    @Mock
    private StrategyModeMapper strategyModeMapper;

    @Mock
    private DeviceInstanceService deviceInstanceService;

    private StrategyService service() {
        return new StrategyService(strategyMapper, evaluationMapper, strategyModeMapper,
                deviceInstanceService, new ObjectMapper());
    }

    private static DeviceInstance device() {
        DeviceInstance d = new DeviceInstance();
        d.setId(9L);
        d.setSn("SN-9");
        d.setSiteId(1L);
        return d;
    }

    @Test
    @DisplayName("active 策略回显：mode 取自 params_json，modeName 取字典名")
    void should_mapActiveStrategyFields() {
        when(deviceInstanceService.getById(9L)).thenReturn(device());
        DispatchStrategy active = new DispatchStrategy();
        active.setId(11L);
        active.setSiteId(1L);
        active.setName("标准套利");
        active.setVersionNo(3);
        active.setStatus("active");
        active.setCanaryPct(100);
        active.setParamsJson("{\"mode\":\"STANDARD_ARBITRAGE\",\"deviceId\":9}");
        active.setUpdateTime(LocalDateTime.of(2026, 11, 1, 10, 0));
        when(strategyMapper.selectOne(any())).thenReturn(active);
        StrategyMode mode = new StrategyMode();
        mode.setCode("STANDARD_ARBITRAGE");
        mode.setName("标准套利");
        when(strategyModeMapper.selectOne(any())).thenReturn(mode);

        Map<String, Object> body = service().currentForDevice(9L);

        assertEquals("STANDARD_ARBITRAGE", body.get("mode"));
        assertEquals("标准套利", body.get("modeName"));
        assertEquals(3, body.get("versionNo"));
        assertEquals("active", body.get("status"));
        assertEquals(100, body.get("canaryPct"));
        assertEquals(LocalDateTime.of(2026, 11, 1, 10, 0), body.get("updateTime"));
    }

    @Test
    @DisplayName("站点无 active 策略返回 null（前端按未下发处理）")
    void should_returnNull_when_noActiveStrategy() {
        when(deviceInstanceService.getById(9L)).thenReturn(device());
        when(strategyMapper.selectOne(any())).thenReturn(null);
        assertNull(service().currentForDevice(9L));
    }

    @Test
    @DisplayName("设备不存在抛 404 业务异常")
    void should_throw404_when_deviceMissing() {
        when(deviceInstanceService.getById(9L)).thenReturn(null);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service().currentForDevice(9L));
        assertEquals(404, e.getCode());
    }
}
