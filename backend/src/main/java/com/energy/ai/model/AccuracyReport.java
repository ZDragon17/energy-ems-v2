package com.energy.ai.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 预测回测准确率（可证伪：用目标日之前的数据预测目标日，再与目标日实测对比）。
 *
 * @param targetDate    回测目标日（通常为昨天）
 * @param loadMape      负荷 MAPE（%），无实测时为 null
 * @param loadBasis     负荷预测口径
 * @param loadHours     参与计算的小时数（实测为 0 的小时跳过，避免除零放大）
 * @param pvMape        光伏 MAPE（%），站点无逆变器或目标日无发电时为 null
 * @param pvBasis       光伏预测口径
 * @param pvHours       参与计算的小时数
 */
public record AccuracyReport(LocalDate targetDate,
                             BigDecimal loadMape, String loadBasis, int loadHours,
                             BigDecimal pvMape, String pvBasis, int pvHours) {
}
