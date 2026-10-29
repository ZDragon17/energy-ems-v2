package com.energy.tariff.engine;

import java.math.BigDecimal;

/**
 * 阶梯电价档位（值对象，不可变）。
 *
 * <p>档位按 upperKwh 升序排列；上一档 upperKwh 即本档起点。
 * 例如 (240, 0.50) 表示第 1 档：0~240 kWh 单价 0.50；
 * (400, 0.60) 表示第 2 档：240~400 kWh 单价 0.60。</p>
 *
 * @param upperKwh 本档电量上限（不含）；传 null 表示末档（无上限）
 * @param price    本档单价（元/kWh）
 */
public record StepPrice(Double upperKwh, BigDecimal price) {

    /**
     * 构造一个有上限的档位。
     *
     * @param upper 本档电量上限（不含）
     * @param price 本档单价
     * @return 档位
     */
    public static StepPrice of(double upper, BigDecimal price) {
        return new StepPrice(upper, price);
    }

    /**
     * 构造末档（无上限）。
     *
     * @param price 本档单价
     * @return 档位
     */
    public static StepPrice unlimited(BigDecimal price) {
        return new StepPrice(null, price);
    }
}
