package com.energy.report;

import cn.dev33.satoken.annotation.SaCheckRole;
import cn.dev33.satoken.annotation.SaMode;
import com.alibaba.excel.EasyExcel;
import com.energy.common.result.Result;
import com.energy.common.exception.BusinessException;
import com.energy.system.aop.OpLog;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 自定义报表接口：模板 CRUD + 预览 + Excel 导出。
 *
 * <p>读（模板列表/预览/导出）站点级公共读（服务层站点守卫），写归后台。</p>
 */
@RestController
@RequestMapping("/api/reports")
@RequiredArgsConstructor
public class ReportController {

    private final ReportService service;

    /** 站点报表模板列表。 */
    @GetMapping("/templates")
    public Result<List<ReportTemplate>> templates(@RequestParam Long siteId) {
        return Result.success(service.listBySite(siteId));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "报表", action = "新建报表模板")
    @PostMapping("/templates")
    public Result<ReportTemplate> create(@RequestBody ReportTemplate req) {
        return Result.success(service.create(req));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "报表", action = "修改报表模板")
    @PutMapping("/templates/{id}")
    public Result<ReportTemplate> update(@PathVariable Long id, @RequestBody ReportTemplate req) {
        return Result.success(service.update(id, req));
    }

    @SaCheckRole(value = {"SUPER_ADMIN", "admin"}, mode = SaMode.OR)
    @OpLog(module = "报表", action = "删除报表模板")
    @DeleteMapping("/templates/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return Result.success();
    }

    /**
     * 报表预览（JSON）。
     *
     * @param start 起始日（含，ISO yyyy-MM-dd 或日期时间）
     * @param end   结束日（不含）
     */
    @GetMapping("/{id}/preview")
    public Result<Map<String, Object>> preview(@PathVariable Long id,
                                               @RequestParam Long siteId,
                                               @RequestParam LocalDate start,
                                               @RequestParam LocalDate end) {
        return Result.success(service.generate(id, siteId, start.atStartOfDay(), end.atStartOfDay()));
    }

    /** 报表 Excel 导出（动态表头：首列日期 + 各行指标）。 */
    @GetMapping("/{id}/export")
    public void export(@PathVariable Long id, @RequestParam Long siteId,
                       @RequestParam LocalDate start, @RequestParam LocalDate end,
                       HttpServletResponse response) throws IOException {
        Map<String, Object> data = service.generate(id, siteId, start.atStartOfDay(), end.atStartOfDay());
        @SuppressWarnings("unchecked")
        List<String> columns = (List<String>) data.get("columns");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) data.get("rows");

        // 复审 P3：复用 generate 内已做的归属校验路径，避免二次列表查询与删除竞态
        ReportTemplate template = service.mustGetOwnedForExport(id, siteId);

        List<List<String>> head = new ArrayList<>();
        head.add(List.of("日期"));
        for (Map<String, Object> row : rows) {
            head.add(List.of(rowLabel(row)));
        }
        List<List<Object>> body = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            List<Object> line = new ArrayList<>();
            line.add(columns.get(i));
            for (Map<String, Object> row : rows) {
                line.add(((List<?>) row.get("values")).get(i));
            }
            body.add(line);
        }

        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setCharacterEncoding("utf-8");
        String fileName = URLEncoder.encode(template.getName() + "_"
                + start.format(DateTimeFormatter.ISO_LOCAL_DATE) + "_"
                + end.minusDays(1).format(DateTimeFormatter.ISO_LOCAL_DATE), StandardCharsets.UTF_8)
                .replace("+", "%20"); // RFC 5987：空格应编码为 %20 而非 +
        response.setHeader("Content-Disposition", "attachment;filename*=utf-8''" + fileName + ".xlsx");
        EasyExcel.write(response.getOutputStream())
                .head(head)
                .sheet("报表")
                .doWrite(body);
    }

    @SuppressWarnings("unchecked")
    private static String rowLabel(Map<String, Object> row) {
        String label = String.valueOf(row.get("label"));
        return "AVG".equals(row.get("agg")) ? label + "(均值)" : label;
    }
}
