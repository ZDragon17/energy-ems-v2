package com.energy.revenue.calc;

import com.energy.common.exception.BusinessException;

/**
 * 投资回本月数计算器（纯 POJO，无 Spring / DB 依赖）。
 *
 * <p>回本月数 = 初始投资 / 月均收益。月均收益为 0 时无法回本，
 * 抛 {@link BusinessException} 提示参数非法。</p>
 */
public class InvestmentCalculator {

    /**
     * 计算回本月数（向上取整到整数月）。
     *
     * @param investment     初始投资（元）
     * @param monthlyRevenue 月均收益（元/月）
     * @return 回本月数
     * @throws BusinessException 月均收益 &lt;= 0 时抛出
     */
    public int paybackMonths(double investment, double monthlyRevenue) {
        if (monthlyRevenue <= 0) {
            throw new BusinessException("月均收益必须大于 0，无法计算回本月数");
        }
        double months = investment / monthlyRevenue;
        // 向上取整，例如 20.0 个月返回 20，20.1 个月返回 21
        return (int) Math.ceil(months);
    }
}
