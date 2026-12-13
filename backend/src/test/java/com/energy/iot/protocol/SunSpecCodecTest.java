package com.energy.iot.protocol;

import com.energy.common.exception.BusinessException;
import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.thingmodel.SunSpecPointMapCache;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.InputStream;
import java.math.BigDecimal;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 真实 SunSpec RTU 帧解码测试。帧由官方模型定义生成的寄存器链构造，
 * 覆盖模型自发现、动态 scale factor、未知模型跳过与各类 fail-closed。
 */
@ExtendWith(MockitoExtension.class)
class SunSpecCodecTest {

    @Mock
    private SunSpecPointMapCache cache;

    private SunSpecCodec codec;
    private Properties frames;

    @BeforeEach
    void setUp() throws Exception {
        codec = new SunSpecCodec(new SunSpecModelCatalog(), cache);
        frames = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/sunspec/test-frames.txt")) {
            assertNotNull(in, "缺少 SunSpec 测试帧资源");
            frames.load(in);
        }
    }

    private Map<String, BigDecimal> decode(String key, Integer frameStart) {
        byte[] payload = HexFormat.of().parseHex(frames.getProperty(key));
        DeviceContext ctx = frameStart == null
                ? DeviceContext.of("SUNSPEC-SIM-001", "sunspec", null, null, 5L)
                : DeviceContext.of("SUNSPEC-SIM-001", "sunspec", null, null, 5L, frameStart);
        return codec.decode(payload, ctx).stream()
                .collect(Collectors.toMap(TelemetryFrame::metric, TelemetryFrame::value));
    }

    private static void assertValue(Map<String, BigDecimal> values, String metric, String expected) {
        assertEquals(0, new BigDecimal(expected).compareTo(values.get(metric)),
                () -> metric + " 期望 " + expected + "，实际 " + values.get(metric));
    }

    @Test
    void should_decodeOfficialModelChainWithDynamicScaleFactors() {
        when(cache.byProduct(any())).thenReturn(List.of());
        Map<String, BigDecimal> values = decode("NORMAL", 0);
        assertEquals(6, values.size());
        assertValue(values, "activePower", "8560");       // W int16 8560 × 10^0
        assertValue(values, "gridFrequency", "50.02");    // 5002 × 10^-2
        assertValue(values, "innerTemp", "36.0");         // 360 × 10^-1
        assertValue(values, "deviceStatus", "4");         // enum16，无 SF
        assertValue(values, "dcPower", "8580");
        assertValue(values, "totalYield", "18436.000");   // 1843600 × 10^1 Wh × 10^-3 → kWh
    }

    @Test
    void should_recomputeWhenScaleFactorRegisterChangesWithoutChangingRawValue() {
        when(cache.byProduct(any())).thenReturn(List.of());
        Map<String, BigDecimal> values = decode("SF_MINUS_1", 0);
        // 原始 W 寄存器仍是 8560，只有 W_SF 从 0 变成 -1
        assertValue(values, "activePower", "856.0");
        assertValue(values, "gridFrequency", "50.02");
    }

    @Test
    void should_skipUnknownModelByDeclaredLength() {
        when(cache.byProduct(any())).thenReturn(List.of());
        // 帧从 68 开始：Inverter(103) → Vendor(65001,L=2) → End(0xFFFF)
        Map<String, BigDecimal> values = decode("VENDOR", 68);
        assertValue(values, "activePower", "8560");
        assertValue(values, "gridFrequency", "50.02");
    }

    @Test
    void should_rejectWhenFrameStartMissing() {
        BusinessException e = assertThrows(BusinessException.class, () -> decode("NORMAL", null));
        assertTrue(e.getMessage().contains("起始寄存器地址"));
    }

    @Test
    void should_rejectBadCrc() {
        byte[] payload = HexFormat.of().parseHex(frames.getProperty("NORMAL"));
        payload[payload.length - 1] ^= 0x01;
        BusinessException e = assertThrows(BusinessException.class,
                () -> codec.decode(payload, DeviceContext.of("SUNSPEC-SIM-001", "sunspec",
                        null, null, 5L, 0)));
        assertTrue(e.getMessage().contains("校验失败"));
    }

    @Test
    void should_rejectModelLengthMismatchWithOfficialDefinition() {
        BusinessException e = assertThrows(BusinessException.class, () -> decode("BAD_LEN", 0));
        assertTrue(e.getMessage().contains("官方定义 L=50"), e.getMessage());
    }

    @Test
    void should_rejectOutOfRangeScaleFactor() {
        when(cache.byProduct(any())).thenReturn(List.of());
        BusinessException e = assertThrows(BusinessException.class, () -> decode("BAD_SF", 0));
        assertTrue(e.getMessage().contains("scale factor"), e.getMessage());
    }

    @Test
    void should_rejectModbusExceptionResponse() {
        // 异常响应 FC=0x83 + exception code 0x02，CRC 无需正确（先识别异常再校验）
        byte[] exceptionFrame = HexFormat.of().parseHex("0183020000");
        BusinessException e = assertThrows(BusinessException.class,
                () -> codec.decode(exceptionFrame, DeviceContext.of("SUNSPEC-SIM-001", "sunspec",
                        null, null, 5L, 0)));
        assertTrue(e.getMessage().contains("异常响应"), e.getMessage());
    }

    @Test
    void should_useConfiguredMetricAndUnitScaleOverride() {
        when(cache.byProduct(any())).thenReturn(List.of(
                new SunSpecPointMapCache.PointMapDef(103, "W", "powerFromDb", -3)));
        Map<String, BigDecimal> values = decode("NORMAL", 0);
        assertEquals(1, values.size(), "显式配置后只解码配置中的点位");
        assertValue(values, "powerFromDb", "8.560");
        assertTrue(!values.containsKey("activePower"));
    }
}
