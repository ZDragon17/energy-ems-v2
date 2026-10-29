package com.energy.tariff.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@link SteppedTariffEngine} 边界测试。
 *
 * <p>覆盖：多档分段累计、刚好落在档位边界、超过末档（unlimited）、空/0 输入。</p>
 */
class SteppedTariffEngineTest {

    private final SteppedTariffEngine engine = new SteppedTariffEngine();

    /** 标准三档：0-240 @0.50，240-400 @0.60，400+ @0.80。 */
    private List<StepPrice> threeSteps() {
        return List.of(
                StepPrice.of(240, new BigDecimal("0.50")),
                StepPrice.of(400, new BigDecimal("0.60")),
                StepPrice.unlimited(new BigDecimal("0.80"))
        );
    }

    @Test
    @DisplayName("总电量500：240*0.5 + 160*0.6 + 100*0.8 = 120+96+80 = 296")
    void should_correctFee_when_totalAcrossThreeSteps() {
        BigDecimal fee = engine.calculate(threeSteps(), 500.0);
        assertEquals(0, new BigDecimal("296.00").compareTo(fee));
    }

    @Test
    @DisplayName("边界 240 kWh：全部落在第一档 → 120.00")
    void should_firstStepOnly_when_totalExactlyAtFirstBoundary() {
        BigDecimal fee = engine.calculate(threeSteps(), 240.0);
        assertEquals(0, new BigDecimal("120.00").compareTo(fee));
    }

    @Test
    @DisplayName("边界 240.01 kWh：跨到第二档 0.01 → 120 + 0.006 = 120.01（四舍五入）")
    void should_crossSecondStep_when_totalJustOverFirstBoundary() {
        BigDecimal fee = engine.calculate(threeSteps(), 240.01);
        // 240*0.50 = 120.00；0.01*0.60 = 0.006 → 合计 120.006 → 120.01
        assertEquals(0, new BigDecimal("120.01").compareTo(fee));
    }

    @Test
    @DisplayName("总电量 0：返回 0")
    void should_zero_when_totalKwhZero() {
        BigDecimal fee = engine.calculate(threeSteps(), 0.0);
        assertEquals(0, BigDecimal.ZERO.compareTo(fee));
    }

    @Test
    @DisplayName("空档位列表：返回 0")
    void should_zero_when_stepsEmpty() {
        BigDecimal fee = engine.calculate(List.of(), 100.0);
        assertEquals(0, BigDecimal.ZERO.compareTo(fee));
    }
}
