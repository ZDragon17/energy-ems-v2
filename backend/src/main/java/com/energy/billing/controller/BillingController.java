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
import com.energy.common.excel.ExcelExport;
import com.energy.billing.service.BillDailyService;
import com.energy.billing.service.BillMonthlyService;
import com.energy.billing.service.ManualMeterService;
import com.energy.common.exception.BusinessException;
import com.energy.common.result.Result;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 账单相关接口。
 */
@RestController
@RequestMapping("/api/billing")
@RequiredArgsConstructor
@Slf4j
public class BillingController {

    private final BillDailyService billDailyService;
    private final BillMonthlyService billMonthlyService;
    private final ManualMeterService manualMeterService;
    private final BillingJobService billingJobService;
    private final com.energy.revenue.service.RevenueService revenueService;
    private final com.energy.billing.service.BillPaymentService billPaymentService;

    /**
     * 生成日账单（管理员：走幂等引擎，同 siteId+date+version 重复触发零重复执行）。
     *
     * @param req 请求（billVersion 缺省 1；费率变更重算显式递增）
     * @return 任务记录
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/daily/generate")
    public Result<BillingJobRecord> generateDaily(@Valid @RequestBody DailyBillRequest req) {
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
     * 导出日账单（xlsx）：与日账单列表同筛选口径（站点 + 日期区间）。
     *
     * <p>取数在写响应头之前完成——站点越权（403）必须以业务语义抛出，而不是变成
     * HTTP 500 空响应体（与月账单导出同口径）。</p>
     *
     * @param siteId   站点ID，可空（全部可见站点）
     * @param start    起始日期
     * @param end      结束日期
     * @param response 响应
     */
    @GetMapping("/export/daily")
    public void exportDaily(@RequestParam(required = false) Long siteId,
                            @RequestParam(required = false) LocalDate start,
                            @RequestParam(required = false) LocalDate end,
                            HttpServletResponse response) {
        // 用带站点可见性校验的列表取数（不复用无校验的 listActiveBetween）：
        // 未指定站点时按会话可见站点集合过滤，超管不受限——导出不能成为越权读取的口子。
        // 分页拉全量（复审 B-6：原单页 5000 行静默截断）；200_000 行硬上限兜底内存与响应时间，
        // 超限显式报错提示缩小窗口而非无声丢数据。
        List<List<String>> head = List.of(
                List.of("账单日期"), List.of("总电量(kWh)"), List.of("峰段(kWh)"), List.of("平段(kWh)"),
                List.of("谷段(kWh)"), List.of("电度电费(元)"), List.of("需量电费(元)"), List.of("总电费(元)"));
        List<List<Object>> body = new ArrayList<>();
        final int pageSize = 5000;
        final int hardCap = 200_000;
        long pageNo = 1;
        long total = 0;
        while (true) {
            Page<BillDaily> page = billDailyService.page(siteId, start, end, pageNo, pageSize);
            List<BillDaily> records = page.getRecords();
            if (records.isEmpty()) {
                break;
            }
            for (BillDaily b : records) {
                body.add(List.of(
                        b.getBillDate(), nz(b.getKwh()), nz(b.getPeakKwh()), nz(b.getFlatKwh()), nz(b.getValleyKwh()),
                        nz(b.getEnergyFee()), nz(b.getDemandFee()), nz(b.getTotalFee())));
            }
            total += records.size();
            if (total >= page.getTotal()) {
                break;
            }
            if (total >= hardCap) {
                throw new com.energy.common.exception.BusinessException(400,
                        "日账单导出超过 " + hardCap + " 行上限（当前 " + total + "/" + page.getTotal()
                                + "），请缩小日期范围或指定站点后重试");
            }
            pageNo++;
        }
        ExcelExport.write(response, "日账单-" + (start == null ? "全部" : start.toString()) + ".xlsx",
                "日账单", head, body);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /**
     * 生成月账单（管理员：走幂等引擎）。
     *
     * @param req 请求（billVersion 缺省 1；费率变更重算显式递增）
     * @return 任务记录
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @PostMapping("/monthly/generate")
    public Result<BillingJobRecord> generateMonthly(@Valid @RequestBody MonthlyBillRequest req) {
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
     * 确认月账单（generated → confirmed，客户核对无误；CAS 防重复确认）。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @com.energy.system.aop.OpLog(module = "计费", action = "确认月账单")
    @PostMapping("/monthly/{id}/confirm")
    public Result<BillMonthly> confirmMonthly(@PathVariable Long id) {
        return Result.success(billPaymentService.confirm(id));
    }

    /**
     * 封账月账单（复审 CT-04 补 javadoc）：confirmed/paid → locked 终态。
     * 前置：仅已结束自然月、月单与日单逐项对账一致、无既有账期。
     * 封账后该月日/月账单全部禁改（收益账同口径 409，见 RevenueService.periodLocked）。
     *
     * @param id 月账单ID
     * @return 封账后的月账单（含 billingPeriodId）
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @com.energy.system.aop.OpLog(module = "计费", action = "月账单封账")
    @PostMapping("/monthly/{id}/close")
    public Result<BillMonthly> closeMonthly(@PathVariable Long id) {
        return Result.success(billMonthlyService.close(id));
    }

    /**
     * 登记一笔收款（仅 confirmed 账单；合计 ≥ totalFee 自动置 paid）。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @com.energy.system.aop.OpLog(module = "计费", action = "登记收款")
    @PostMapping("/monthly/{id}/payments")
    public Result<com.energy.billing.entity.BillPayment> registerPayment(
            @PathVariable Long id, @RequestBody com.energy.billing.entity.BillPayment req) {
        return Result.success(billPaymentService.register(id, req));
    }

    /**
     * 查询月账单收款流水。
     */
    @GetMapping("/monthly/{id}/payments")
    public Result<List<com.energy.billing.entity.BillPayment>> listPayments(@PathVariable Long id) {
        return Result.success(billPaymentService.list(id));
    }

    /**
     * 删除错录的收款（仅登记人本人、当日、未开发票）。
     */
    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @com.energy.system.aop.OpLog(module = "计费", action = "删除收款")
    @DeleteMapping("/monthly/{id}/payments/{paymentId}")
    public Result<Void> deletePayment(@PathVariable Long id, @PathVariable Long paymentId) {
        billPaymentService.delete(id, paymentId);
        return Result.success(null);
    }

    /**
     * 收益构成（前端收益报表页「本月明细」卡片）：三项数值均来自同月/同可见站点
     * {@code revenue_daily} 的套利收益 / 需量管理节省 / 服务费收入，不再用月购电
     * 成本冒充收益（F2）。
     *
     * <p>接口路径、数组结构与 code（energyFee/demandFee/serviceFee）保持兼容：
     * energyFee ← arbitrage_fee、demandFee ← demand_save_fee、serviceFee ← service_fee；
     * 旧 code 仅作兼容别名，业务含义已纠正为真实收益。月份选择沿用现有规则：
     * 指定站点/可见站点最新月账单所在月；无月账单取当前月。三项严格同月同站点集合。
     * 只读展示已有收益，不重算历史账单/收益，也不修改 revenue_daily 计算口径。</p>
     *
     * @param siteId 站点ID（可空=全部可见站点聚合）
     * @return 构成列表 [{code, name, value, month}]
     */
    @GetMapping("/composition")
    public Result<List<java.util.Map<String, Object>>> composition(
            @RequestParam(required = false) Long siteId) {
        com.energy.common.context.TenantContext.assertSiteVisible(siteId);
        // 月份规则先沿用现有：最新账期月账单所在月；无月账单取当前月
        List<BillMonthly> months = billMonthlyService.latestMonthRows(siteId);
        java.time.YearMonth feeMonth = java.time.YearMonth.now();
        if (!months.isEmpty()) {
            feeMonth = java.time.YearMonth.parse(months.get(0).getBillMonth());
        }
        // 收益与购电成本是两类账：三项均读 revenue_daily，不用成本相减推算收益
        com.energy.revenue.service.RevenueService.MonthRevenueSummary rev =
                revenueService.monthRevenueSummary(siteId, feeMonth);
        String month = feeMonth.toString();
        List<java.util.Map<String, Object>> items = List.of(
                java.util.Map.of("code", "energyFee", "name", "套利收益",
                        "value", rev.arbitrageFee(), "month", month),
                java.util.Map.of("code", "demandFee", "name", "需量管理收益",
                        "value", rev.demandSaveFee(), "month", month),
                java.util.Map.of("code", "serviceFee", "name", "服务费收入",
                        "value", rev.serviceFee(), "month", month));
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
     * @param year     年份（可空）
     * @param month    精确账期 yyyy-MM（可空；与 year 同给须一致，否则 400）
     * @param response HttpServletResponse
     */
    @GetMapping("/export/monthly")
    public void exportMonthly(@RequestParam(required = false) Long siteId,
                              @RequestParam(required = false) Integer year,
                              @RequestParam(name = "month", required = false) String month,
                              HttpServletResponse response) {
        // 先取数再写响应头：站点越权（403）等业务异常必须在输出流打开前抛给全局异常处理器。
        // 旧写法把取数放进 try 且 catch(Exception) 统一转 RuntimeException——越权时只能得到
        // HTTP 500 空响应体（走查实测 /export/monthly?siteId=205），既丢了 403 语义，
        // 也把「无权限」误报成服务故障。
        List<BillMonthlyExcelRow> rows = billMonthlyService.excelRows(siteId, year, month);
        try {
            String label = month != null && !month.isBlank() ? month.trim()
                    : (year == null ? "全部" : year.toString());
            String fileName = URLEncoder.encode("月账单-" + label + ".xlsx", StandardCharsets.UTF_8);
            response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            response.setCharacterEncoding("utf-8");
            response.setHeader("Content-disposition", "attachment;filename*=utf-8''" + fileName);
            EasyExcel.write(response.getOutputStream(), BillMonthlyExcelRow.class)
                    .sheet("月账单")
                    .doWrite(rows);
        } catch (IOException e) {
            // 只兜「写出失败」这一种；异常详情进日志，不回显给客户端（避免内部信息外泄）
            log.warn("月账单导出写出失败: siteId={} year={} month={}", siteId, year, month, e);
            throw new BusinessException(500, "导出月账单失败，请稍后重试");
        }
    }
}
