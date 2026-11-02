package com.energy.ai.model;

import java.time.LocalDate;
import java.util.List;

/**
 * 预测结果（带口径说明）：前端据 basis 告知用户预测依据，不把理论曲线伪装成实测校准结果。
 *
 * @param targetDate 预测目标日
 * @param points     24 点预测
 * @param basis      预测口径：weekday-weighted / weekend-weighted / recent-weighted（负荷）；
 *                   history-calibrated / theoretical（光伏）
 * @param sampleDays 参与计算的历史天数（theoretical 为 0）
 */
public record ForecastResult(LocalDate targetDate, List<ForecastPoint> points, String basis, int sampleDays) {
}
