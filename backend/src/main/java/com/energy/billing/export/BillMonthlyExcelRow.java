package com.energy.billing.export;

import com.alibaba.excel.annotation.ExcelProperty;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 月账单导出 Excel 行模型。
 */
@Data
public class BillMonthlyExcelRow {

    /** 站点ID */
    @ExcelProperty("站点ID")
    private Long siteId;

    /** 账单月份 */
    @ExcelProperty("账单月份")
    private String billMonth;

    /** 总电量 kWh */
    @ExcelProperty("总电量(kWh)")
    private BigDecimal kwh;

    /** 电度电费（元） */
    @ExcelProperty("电度电费(元)")
    private BigDecimal energyFee;

    /** 需量电费（元） */
    @ExcelProperty("需量电费(元)")
    private BigDecimal demandFee;

    /** 总电费（元） */
    @ExcelProperty("总电费(元)")
    private BigDecimal totalFee;

    /** 状态 */
    @ExcelProperty("状态")
    private String status;
}
