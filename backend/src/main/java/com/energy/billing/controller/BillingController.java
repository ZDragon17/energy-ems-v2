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
    private final com.energy.revenue.service.RevenueService revenueService;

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
     * 收益构成（前端收益报表页「本月明细」卡片）：按最近月账单聚合电度/需量电费，
     * 服务费收入随最新月账单所在月的 revenue_daily.service_fee 求和（不再写死 0）。
     *
     * <p>前端 api/billing.ts 的 getRevenueComposition 调用本端点。口径：三项同取
     * 最新一期月账单所在月（复审 P1-1：同卡片混拼「10 月整月电费 + 11 月 1 天服务费」
     * 无意义）；无月账单时服务费退回当月。无数据项为 0。每项带 code 字段
     * （energyFee/demandFee/serviceFee）供前端按 code 匹配，name 保留中文显示名；
     * 每项另带 month（yyyy-MM，数据所属账期）。</p>
     *
     * @param siteId 站点ID（可空=全部可见站点聚合）
     * @return 构成列表 [{code, name, value, month}]
     */
    @GetMapping("/composition")
    public Result<List<java.util.Map<String, Object>>> composition(
            @RequestParam(required = false) Long siteId) {
        com.energy.common.context.TenantContext.assertSiteVisible(siteId);
        // 只取最新账期行（此前拉全史后内存过滤，月账单随年累积线性无界）
        List<BillMonthly> months = billMonthlyService.latestMonthRows(siteId);
        java.math.BigDecimal energy = java.math.BigDecimal.ZERO;
        java.math.BigDecimal demand = java.math.BigDecimal.ZERO;
        java.time.YearMonth feeMonth = java.time.YearMonth.now();
        if (!months.isEmpty()) {
            // list 按账期倒序，同一账期每个站点一行：取最新账期，并对该账期全部可见站点求和。
            // 不能只取 months.get(0)：那只是某一个站点的账单，会与按站点汇总的服务费口径不一致
            String latestMonth = months.get(0).getBillMonth();
            feeMonth = java.time.YearMonth.parse(latestMonth);
            for (BillMonthly m : months) {
                if (!latestMonth.equals(m.getBillMonth())) {
                    continue;
                }
                energy = energy.add(m.getEnergyFee() == null ? java.math.BigDecimal.ZERO : m.getEnergyFee());
                demand = demand.add(m.getDemandFee() == null ? java.math.BigDecimal.ZERO : m.getDemandFee());
            }
        }
        // 服务费收入：与电度/需量同月（最新月账单所在月）的日收益 service_fee 求和
        java.math.BigDecimal serviceFee = revenueService.monthServiceFee(siteId, feeMonth);
        // month 随每项回传（yyyy-MM）：数据取自最新月账单所在月而非自然当月，
        // 前端卡片标题据此动态显示，避免 11 月初标题写“本月”却展示 10 月数据
        String month = feeMonth.toString();
        List<java.util.Map<String, Object>> items = List.of(
                java.util.Map.of("code", "energyFee", "name", "套利收益", "value", energy, "month", month),
                java.util.Map.of("code", "demandFee", "name", "需量管理收益", "value", demand, "month", month),
                java.util.Map.of("code", "serviceFee", "name", "服务费收入", "value", serviceFee, "month", month));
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
