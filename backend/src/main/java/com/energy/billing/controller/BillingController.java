package com.energy.billing.controller;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.alibaba.excel.EasyExcel;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.billing.dto.DailyBillRequest;
import com.energy.billing.dto.ManualMeterRequest;
import com.energy.billing.dto.MonthlyBillRequest;
import com.energy.billing.engine.BillingJobRecord;
import com.energy.billing.engine.BillingJobService;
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
    private final BillingJobService billingJobService;

    /**
     * 生成日账单（管理员：走幂等引擎，同 siteId+date+version 重复触发零重复执行）。
     *
     * @param req 请求（billVersion 缺省 1；费率变更重算显式递增）
     * @return 任务记录
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/daily/generate")
    public Result<BillingJobRecord> generateDaily(@RequestBody DailyBillRequest req) {
        int version = req.getBillVersion() == null ? 1 : req.getBillVersion();
        return Result.success(billingJobService.runDailyBill(req.getSiteId(), req.getDate(), version));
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
     * 生成月账单（管理员：走幂等引擎）。
     *
     * @param req 请求（billVersion 缺省 1；费率变更重算显式递增）
     * @return 任务记录
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/monthly/generate")
    public Result<BillingJobRecord> generateMonthly(@RequestBody MonthlyBillRequest req) {
        int version = req.getBillVersion() == null ? 1 : req.getBillVersion();
        return Result.success(billingJobService.runMonthlyBill(req.getSiteId(), req.getYyyyMM(), version));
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
     * 收益构成（前端收益报表页「本月明细」卡片）：按最近月账单聚合电度/需量电费。
     *
     * <p>前端 api/billing.ts 的 getRevenueComposition 调用本端点；此前后端缺失该路由，
     * 404 被全局处理器包装成 500 信封（E2E 发现）。口径：取最新一期月账单，
     * 无账单时返回全 0 构成。</p>
     *
     * @param siteId 站点ID（可空=全部可见站点聚合）
     * @return 构成列表 [{name, value}]
     */
    @GetMapping("/composition")
    public Result<List<java.util.Map<String, Object>>> composition(
            @RequestParam(required = false) Long siteId) {
        com.energy.common.context.TenantContext.assertSiteVisible(siteId);
        List<BillMonthly> months = billMonthlyService.list(siteId, null);
        java.math.BigDecimal energy = java.math.BigDecimal.ZERO;
        java.math.BigDecimal demand = java.math.BigDecimal.ZERO;
        if (!months.isEmpty()) {
            BillMonthly latest = months.get(0);
            energy = latest.getEnergyFee() == null ? energy : latest.getEnergyFee();
            demand = latest.getDemandFee() == null ? demand : latest.getDemandFee();
        }
        List<java.util.Map<String, Object>> items = List.of(
                // 项名对齐前端 Report.vue 的语义匹配（套利≈电度电费/需量/服务），
                // 充电服务费暂无月账单来源，恒 0（有日收益后由 revenue 侧补充）
                java.util.Map.of("name", "套利收益", "value", energy),
                java.util.Map.of("name", "需量管理收益", "value", demand),
                java.util.Map.of("name", "服务费收入", "value", java.math.BigDecimal.ZERO));
        return Result.success(items);
    }

    /**
     * 录入手工抄表（管理员）。
     * <p>注意：当前计费引擎只从 device_telemetry 的 importKwh 聚合电量，
     * 人工抄表记录仅作台账留存，不参与计费；接线与否待 Wave C 业务对账后决定。
     *
     * @param req 请求
     * @return 记录
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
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
