package com.energy.tariff.engine;

import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;

/**
 * 阶梯电价计算引擎（纯 POJO，无 Spring / DB 依赖）。
 *
 * <p>按档位分段累计电费：每一档只对落在该档区间内的电量按本档单价计费，
 * 超出部分进入下一档。末档 upperKwh 传 null 表示无上限。</p>
 */
@Slf4j
public class SteppedTariffEngine {

    /**
     * 计算阶梯电费。
     *
     * @param steps     档位列表（无需预先排序，方法内按 upperKwh 升序排列；null 视为末档排最后）
     * @param totalKwh  总用电量 kWh
     * @return 电费合计（元，保留 2 位小数）
     */
    public BigDecimal calculate(List<StepPrice> steps, double totalKwh) {
        if (steps == null || steps.isEmpty() || totalKwh <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        List<StepPrice> sorted = steps.stream()
                .sorted(Comparator.comparing(StepPrice::upperKwh,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();

        BigDecimal fee = BigDecimal.ZERO;
        double remaining = totalKwh;
        double prevUpper = 0.0;

        for (StepPrice s : sorted) {
            if (remaining <= 0) {
                break;
            }
            double upper = s.upperKwh() == null ? Double.MAX_VALUE : s.upperKwh();
            double tierSize = Math.max(0.0, upper - prevUpper);
            if (tierSize <= 0) {
                continue;
            }
            double used = Math.min(remaining, tierSize);
            fee = fee.add(s.price().multiply(BigDecimal.valueOf(used)));
            remaining -= used;
            prevUpper = upper;
        }
        // 末档非「上不封顶」时超出电量静默丢弃 = 0 元计费（P2 修复：与 TOU 覆盖缺口同级别的
        // 静默少计，须可观测）；引擎保持纯函数语义，留痕交日志，方案保存侧应强制末档 null
        if (remaining > 0) {
            log.warn("stepped tariff: {} kWh beyond last tier upper bound (末档未设上不封顶), "
                    + "billed as 0: upperKwh={}, totalKwh={}", remaining, prevUpper, totalKwh);
        }
        return fee.setScale(2, RoundingMode.HALF_UP);
    }
}
