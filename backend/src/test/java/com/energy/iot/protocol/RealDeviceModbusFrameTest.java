package com.energy.iot.protocol;

import com.energy.device.decoder.TelemetryFrame;
import com.energy.device.thingmodel.RegisterMapCache;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 真实设备帧回归：帧样本由 simulators/huawei_sun2000/gateway.py 从真实寄存器空间
 * 经 Modbus TCP FC03 采集，按 Modbus RTU 线格式（含 CRC）导出。
 *
 * <p>华为点位是稀疏的绝对地址（32064、32080、32085、32106…），网关一次读连续
 * 地址块。本用例验证项目解码器能否按绝对地址正确取字，而不是按"映射顺序紧凑排列"
 * 错位读取。通用 ModbusRtuCodec 按紧凑布局解码这些帧会把 activePower 读成 0、
 * totalYield 读成 5.12——这正是新增 HuaweiSun2000Codec 的原因。</p>
 */
@ExtendWith(MockitoExtension.class)
class RealDeviceModbusFrameTest {

    /** iter01_fc03_32064_32090.hex: 起始 32064，27 个寄存器 */
    private static final String BLOCK_INVERTER =
            "0103360000229100000000000000000000000000000000000000000000000000000000000021880000015703de138a25e40168000002000000e968";
    /** iter01_fc03_32106_32115.hex: 起始 32106，10 个寄存器 */
    private static final String BLOCK_ENERGY =
            "010314001c2190000000000000000000000000000010684ec0";
    /** iter01_fc03_37113_37114.hex: 起始 37113，2 个寄存器（int32 高字在前） */
    private static final String BLOCK_METER =
            "01030400002048e3c5";

    @Mock
    private RegisterMapCache registerMapCache;

    @InjectMocks
    private HuaweiSun2000Codec codec;

    private static RegisterMapCache.RegisterDef def(String metric, int addr, int scale, String type) {
        return new RegisterMapCache.RegisterDef(metric, addr, scale, type);
    }

    /** 华为 SUN2000 真实点位映射（与 thing_register_map 中产品 5 的配置一致） */
    private static List<RegisterMapCache.RegisterDef> huaweiMap() {
        return List.of(
                def("dcPower", 32064, 3, "int32"),
                def("activePower", 32080, 3, "int32"),
                def("reactivePower", 32082, 3, "int32"),
                def("powerFactor", 32084, 3, "int16"),
                def("gridFrequency", 32085, 2, "uint16"),
                def("efficiency", 32086, 2, "uint16"),
                def("innerTemp", 32087, 1, "int16"),
                def("deviceStatus", 32089, 0, "uint16"),
                def("faultCode", 32090, 0, "uint16"),
                def("totalYield", 32106, 2, "uint32"),
                def("dailyYield", 32114, 2, "uint32"),
                def("gridPower", 37113, 0, "int32"));
    }

    private List<TelemetryFrame> decodeAll() {
        when(registerMapCache.byProduct(any())).thenReturn(huaweiMap());
        List<TelemetryFrame> all = new ArrayList<>();
        List<String> hexes = List.of(BLOCK_INVERTER, BLOCK_ENERGY, BLOCK_METER);
        List<Integer> starts = List.of(32064, 32106, 37113);
        for (int i = 0; i < hexes.size(); i++) {
            // 起始地址由网关在 MQTT topic 第四段携带，不能从 RTU 帧自身推断
            var ctx = DeviceContext.of("HW-SUN2000-SIM-001", "huawei-sun2000",
                    null, null, 5L, starts.get(i));
            all.addAll(codec.decode(HexFormat.of().parseHex(hexes.get(i)), ctx));
        }
        return all;
    }

    private static void assertValue(List<TelemetryFrame> frames, String metric, String expected) {
        TelemetryFrame frame = frames.stream().filter(f -> metric.equals(f.metric())).findFirst()
                .orElseThrow(() -> new AssertionError("解码结果缺少指标 " + metric));
        assertEquals(0, new BigDecimal(expected).compareTo(frame.value()),
                () -> metric + " 解码错误: expected=" + expected + " actual=" + frame.value());
    }

    @Test
    @DisplayName("真实华为 SUN2000 连续地址块：按绝对地址还原功率/频率/温度/电量")
    void should_decodeRealVendorBlockByAbsoluteAddress() {
        List<TelemetryFrame> frames = decodeAll();
        System.out.println("decoded = " + frames);
        assertValue(frames, "dcPower", "8.849");
        assertValue(frames, "activePower", "8.584");
        assertValue(frames, "gridFrequency", "50.02");
        assertValue(frames, "innerTemp", "36.0");
        assertValue(frames, "deviceStatus", "512");
        assertValue(frames, "totalYield", "18436.00");
        assertValue(frames, "gridPower", "8264");
        assertTrue(frames.stream().noneMatch(f -> f.metric().startsWith("register_")),
                "出现了未映射的占位指标，说明按映射序号而非绝对地址取字");
    }

    @Test
    @DisplayName("缺少 topic 携带的起始地址时拒绝解码，绝不猜测寄存器块")
    void should_rejectWhenStartAddressMissing() {
        var ctx = DeviceContext.of("HW-SUN2000-SIM-001", "huawei-sun2000", null, null, 5L);
        org.junit.jupiter.api.Assertions.assertThrows(
                com.energy.common.exception.BusinessException.class,
                () -> codec.decode(HexFormat.of().parseHex(BLOCK_METER), ctx));
    }
}
