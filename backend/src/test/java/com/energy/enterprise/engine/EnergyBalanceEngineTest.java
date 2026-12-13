package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 多能源平衡引擎单测。 */
class EnergyBalanceEngineTest {

    @Test
    @DisplayName("饱和蒸汽焓值按表插值")
    void steamEnthalpyInterpolation() {
        BigDecimal at100 = EnergyBalanceEngine.saturatedSteamEnthalpy(new BigDecimal("100"));
        assertEquals(0, new BigDecimal("2676").compareTo(at100));
        BigDecimal at110 = EnergyBalanceEngine.saturatedSteamEnthalpy(new BigDecimal("110"));
        assertTrue(at110.compareTo(at100) > 0);
    }

    @Test
    @DisplayName("超出焓值表的温度直接报错，不做平推外推")
    void enthalpyOutOfTableRangeRejected() {
        assertThrows(BusinessException.class,
                () -> EnergyBalanceEngine.saturatedSteamEnthalpy(new BigDecimal("400")));
        assertThrows(BusinessException.class,
                () -> EnergyBalanceEngine.saturatedSteamEnthalpy(new BigDecimal("-10")));
    }

    @Test
    @DisplayName("热水比焓按比热近似")
    void hotWaterEnthalpy() {
        EnergyBalanceEngine.EnthalpyResult result = EnergyBalanceEngine.enthalpy(
                "hot_water", new BigDecimal("60"), new BigDecimal("0.3"));
        assertEquals(0, new BigDecimal("251.2080").compareTo(result.enthalpyKjPerKg()));
    }

    @Test
    @DisplayName("压力体积修正回到参考状态")
    void pressureVolumeCorrection() {
        BigDecimal normalized = EnergyBalanceEngine.pressureVolumeCorrection(
                new BigDecimal("100"), new BigDecimal("20"), new BigDecimal("1.0"),
                new BigDecimal("20"), new BigDecimal("1.0"));
        assertEquals(0, new BigDecimal("100").compareTo(normalized));
    }

    @Test
    @DisplayName("管网损耗与设备效率折算")
    void lossAndEfficiency() {
        BigDecimal afterLoss = EnergyBalanceEngine.applyNetworkLoss(
                new BigDecimal("1000"), new BigDecimal("5"));
        assertEquals(0, new BigDecimal("950.0000").compareTo(afterLoss));
        BigDecimal afterEfficiency = EnergyBalanceEngine.applyEfficiency(
                afterLoss, new BigDecimal("0.9"));
        assertEquals(0, new BigDecimal("855.0000").compareTo(afterEfficiency));
        assertThrows(BusinessException.class, () -> EnergyBalanceEngine.applyEfficiency(
                new BigDecimal("10"), new BigDecimal("1.5")));
    }

    @Test
    @DisplayName("能源平衡差额在容差内判平")
    void balanceReconciliation() {
        EnergyBalanceEngine.BalanceResult ok = EnergyBalanceEngine.balance(
                Map.of("grid", new BigDecimal("1000")),
                Map.of("load", new BigDecimal("980")),
                new BigDecimal("5"));
        assertTrue(ok.balanced());
        EnergyBalanceEngine.BalanceResult bad = EnergyBalanceEngine.balance(
                Map.of("grid", new BigDecimal("1000")),
                Map.of("load", new BigDecimal("800")),
                new BigDecimal("5"));
        assertFalse(bad.balanced());
    }
}
