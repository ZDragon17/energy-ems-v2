package com.energy.tariff.engine;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 需量电费计算器（纯 POJO，无 DB 依赖）。
 *
 * <p>需量电费 = 当月最大需量(kW) × 需量单价(元/kW·月)。
 * 最大需量 &le; 0 时返回 0。</p>
 *
 * <p>标注 {@code @Component} 便于 Spring 注入到 billing 模块；单元测试中可直接 new 或 @Mock。</p>
 */
@Component
public class DemandCalculator {

    /**
     * 计算需量电费。
     *
     * @param maxDemandKw 最大需量 kW
     * @param pricePerKw  需量单价 元/kW·月
     * @return 需量电费（元，保留 2 位小数）
     */
    public BigDecimal calculate(double maxDemandKw, double pricePerKw) {
        if (maxDemandKw <= 0 || pricePerKw <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(maxDemandKw)
                .multiply(BigDecimal.valueOf(pricePerKw))
                .setScale(2, RoundingMode.HALF_UP);
    }
}
