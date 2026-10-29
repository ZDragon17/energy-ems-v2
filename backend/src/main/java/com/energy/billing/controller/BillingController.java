package com.energy.billing.controller;

import com.alibaba.excel.EasyExcel;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.billing.dto.DailyBillRequest;
import com.energy.billing.dto.ManualMeterRequest;
import com.energy.billing.dto.MonthlyBillRequest;
import com.energy.billing.entity.BillDaily;
import com.energy.billing.entity.BillMonthly;
import com.energy.billing.entity.ManualMeter;
import com.energy.billing.export.BillMonthlyExcelRow;
import com.energy.billing.service.BillDailyService;
import com.energy.billing.service.BillMonthlyService;
import com.energy.billing.service.ManualMeterService;
import com.energy.common.result.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletResponse;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/**
 * 账单相关接口。
 */
@RestController
@RequestMapping("/api/billing")
@RequiredArgsConstructor
public class BillingController {

    private final BillDailyService billDailyService;
    private final BillMonthlyService billMonthlyService;
    private final ManualMeterService manualMeterService;

    /**
     * 生成日账单。
     *
     * @param req 请求
     * @return 日账单
     */
    @PostMapping("/daily/generate")
    public Result<BillDaily> generateDaily(@RequestBody DailyBillRequest req) {
        return Result.success(billDailyService.generate(req.getSiteId(), req.getDate()));
    }

    /**
     * 分页查询日账单。
     *
     * @param siteId 站点ID
     * @param start  起始日期 yyyy-MM-dd
     * @param end    结束日期 yyyy-MM-dd
     * @param page   页码，默认 1
     * @param size   每页大小，默认 20
     * @return 分页
     */
    @GetMapping("/daily")
    public Result<Page<BillDaily>> dailyPage(@RequestParam(required = false) Long siteId,
                                             @RequestParam(required = false) LocalDate start,
                                             @RequestParam(required = false) LocalDate end,
                                             @RequestParam(defaultValue = "1") long page,
                                             @RequestParam(defaultValue = "20") long size) {
        return Result.success(billDailyService.page(siteId, start, end, page, size));
    }

    /**
     * 生成月账单。
     *
     * @param req 请求
     * @return 月账单
     */
    @PostMapping("/monthly/generate")
    public Result<BillMonthly> generateMonthly(@RequestBody MonthlyBillRequest req) {
        return Result.success(billMonthlyService.generate(req.getSiteId(), req.getYyyyMM()));
    }

    /**
     * 查询月账单列表。
     *
     * @param siteId 站点ID
     * @param year   年份
     * @return 月账单列表
     */
    @GetMapping("/monthly")
    public Result<List<BillMonthly>> monthlyList(@RequestParam(required = false) Long siteId,
                                                 @RequestParam(required = false) Integer year) {
        return Result.success(billMonthlyService.list(siteId, year));
    }

    /**
     * 录入手工抄表。
     *
     * @param req 请求
     * @return 记录
     */
    @PostMapping("/manual-meter")
    public Result<ManualMeter> createMeter(@RequestBody ManualMeterRequest req) {
        return Result.success(manualMeterService.create(req));
    }

    /**
     * 分页查询手工抄表。
     *
     * @param siteId 站点ID
     * @param start  起始日期
     * @param end    结束日期
     * @param page   页码
     * @param size   每页大小
     * @return 分页
     */
    @GetMapping("/manual-meter")
    public Result<Page<ManualMeter>> meterPage(@RequestParam(required = false) Long siteId,
                                               @RequestParam(required = false) LocalDate start,
                                               @RequestParam(required = false) LocalDate end,
                                               @RequestParam(defaultValue = "1") long page,
                                               @RequestParam(defaultValue = "20") long size) {
        return Result.success(manualMeterService.page(siteId, start, end, page, size));
    }

    /**
     * 导出月账单 Excel。
     *
     * @param siteId   站点ID
     * @param year     年份
     * @param response HttpServletResponse
     */
    @GetMapping("/export/monthly")
    public void exportMonthly(@RequestParam(required = false) Long siteId,
                              @RequestParam(required = false) Integer year,
                              HttpServletResponse response) {
        try {
            String fileName = URLEncoder.encode("月账单-" + (year == null ? "全部" : year) + ".xlsx",
                    StandardCharsets.UTF_8);
            response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            response.setCharacterEncoding("utf-8");
            response.setHeader("Content-disposition", "attachment;filename*=utf-8''" + fileName);

            List<BillMonthlyExcelRow> rows = billMonthlyService.excelRows(siteId, year);
            EasyExcel.write(response.getOutputStream(), BillMonthlyExcelRow.class)
                    .sheet("月账单")
                    .doWrite(rows);
        } catch (Exception e) {
            throw new RuntimeException("导出月账单失败: " + e.getMessage(), e);
        }
    }
}
