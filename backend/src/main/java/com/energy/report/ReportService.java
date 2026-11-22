package com.energy.report;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.dashboard.service.DashboardQueryService;
import com.energy.report.mapper.ReportTemplateMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 自定义报表服务：模板 CRUD + 生成（JSON 预览 / EasyExcel 导出）。
 *
 * <p>口径：行 = 站点遥测指标（SUM/AVG），列 = <b>完整自然日</b>——窗口自动对齐，
 * 部分日不输出；日内缺数该格 null（不补 0）。AVG 为日内小时均值简单平均（未按样本
 * 加权），导出页脚如实声明。非财务结算口径。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportService {

    private final ReportTemplateMapper mapper;
    private final com.energy.site.mapper.SiteMapper siteMapper;
    private final DashboardQueryService dashboardQuery;
    private final ObjectMapper objectMapper;

    /** 模板行定义 */
    public record Row(String ref, String label, String agg) {
    }

    public List<ReportTemplate> listBySite(Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        return mapper.selectList(new LambdaQueryWrapper<ReportTemplate>()
                .eq(ReportTemplate::getSiteId, siteId)
                .eq(ReportTemplate::getTenantId, currentTenantId())
                .orderByAsc(ReportTemplate::getName));
    }

    @Transactional
    public ReportTemplate create(ReportTemplate req) {
        validate(req);
        // 站点不存在时写入会产生孤儿模板（delete 特意不验站点可见性正是为清理孤儿留的口，
        // create 端不能再制造新孤儿）：与 OneLineDiagramService/EvcsPricingService 同口径
        if (siteMapper.selectById(req.getSiteId()) == null) {
            throw new BusinessException(404, "站点不存在");
        }
        TenantContext.assertSiteVisible(req.getSiteId());
        parseRows(req.getRowsJson());
        req.setId(null);
        req.setTenantId(currentTenantId());
        req.setGranularity("day");
        if (req.getEnabled() == null) {
            req.setEnabled(1);
        }
        try {
            mapper.insert(req);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "同站点下模板名已存在: " + req.getName());
        }
        return req;
    }

    @Transactional
    public ReportTemplate update(Long id, ReportTemplate req) {
        ReportTemplate existing = mustGetOwned(id);
        validate(req);
        parseRows(req.getRowsJson());
        existing.setName(req.getName());
        existing.setRowsJson(req.getRowsJson());
        if (req.getEnabled() != null) {
            existing.setEnabled(req.getEnabled());
        }
        existing.setUpdateTime(LocalDateTime.now());
        try {
            mapper.updateById(existing);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "同站点下模板名已存在: " + req.getName());
        }
        return existing;
    }

    @Transactional
    public void delete(Long id) {
        // 删除不校验站点可见性：模板归属租户已由 mustGetOwned 收口；站点软删后
        // assertSiteVisible 查不到站点会把删除挡成 403（R147-1 孤儿模板无法清理）
        ReportTemplate t = mapper.selectById(id);
        if (t == null || !Objects.equals(t.getTenantId(), currentTenantId())) {
            throw new BusinessException(404, "报表模板不存在");
        }
        mapper.deleteById(id);
    }

    /**
     * 报表生成（JSON）。
     *
     * @return {columns:[日期], rows:[{label, unit?, values:[...]}], note}
     */
    public Map<String, Object> generate(Long templateId, Long siteId,
                                        LocalDateTime start, LocalDateTime end) {
        ReportTemplate template = mustGetOwned(templateId);
        Long sid = siteId != null ? siteId : template.getSiteId();
        if (!Objects.equals(sid, template.getSiteId())) {
            throw new BusinessException(400, "模板绑定站点不可换");
        }
        TenantContext.assertSiteVisible(sid);
        List<Row> rows = parseRows(template.getRowsJson());
        LocalDateTime dayStart = start.toLocalDate().atStartOfDay();
        LocalDateTime dayEnd = end.toLocalDate().atStartOfDay();
        if (!dayEnd.isAfter(dayStart)) {
            throw new BusinessException(400, "窗口需至少跨一个自然日（end 为不含）");
        }
        // 窗口上限（异构复审 P1-4：无上限窗口会产生巨量 SQL 与全内存导出，OOM/DoS 面）
        if (dayStart.plusDays(MAX_WINDOW_DAYS).isBefore(dayEnd)) {
            throw new BusinessException(400, "报表窗口最长 " + MAX_WINDOW_DAYS + " 天");
        }

        List<String> columns = new ArrayList<>();
        for (LocalDate d = dayStart.toLocalDate(); d.isBefore(dayEnd.toLocalDate()); d = d.plusDays(1)) {
            columns.add(d.toString());
        }
        List<Map<String, Object>> outRows = new ArrayList<>();
        for (Row row : rows) {
            // DELTA=表码型指标日增量（当日最大−最小）；其余按 AVG/SUM
            String agg = "AVG".equals(row.agg()) ? "AVG" : "DELTA".equals(row.agg()) ? "DELTA" : "SUM";
            TreeMap<LocalDate, BigDecimal> series =
                    dashboardQuery.dailySiteSeries(row.ref(), sid, dayStart, dayEnd, agg);
            List<Object> values = new ArrayList<>();
            for (String col : columns) {
                BigDecimal v = series.get(LocalDate.parse(col));
                values.add(v == null ? null : v.setScale(2, java.math.RoundingMode.HALF_UP));
            }
            Map<String, Object> out = new java.util.LinkedHashMap<>();
            out.put("label", row.label());
            out.put("ref", row.ref());
            out.put("agg", agg); // 归一输出（复审 P3）
            out.put("values", values);
            outRows.add(out);
        }
        return Map.of(
                "columns", columns,
                "rows", outRows,
                "note", "列=完整自然日；空格=当日数据缺失（不补 0）；AVG 行为日内小时均值简单平均；非财务结算口径，且电量行为全日 MAX−MIN 差分（R10 措辞订正），与月账单严格区间分配口径不可比（复审 X-08）");
    }

    /** 导出用：归属校验 + 站点一致性（供控制器复用，避免二次列表查询与删除竞态）。 */
    public ReportTemplate mustGetOwnedForExport(Long id, Long siteId) {
        ReportTemplate t = mustGetOwned(id);
        if (siteId != null && !Objects.equals(t.getSiteId(), siteId)) {
            throw new BusinessException(400, "模板绑定站点不可换");
        }
        return t;
    }

    /** 归属校验：他租户模板 404。 */
    private ReportTemplate mustGetOwned(Long id) {
        ReportTemplate t = mapper.selectById(id);
        if (t == null || !Objects.equals(t.getTenantId(), currentTenantId())) {
            throw new BusinessException(404, "报表模板不存在");
        }
        TenantContext.assertSiteVisible(t.getSiteId());
        return t;
    }

    /** 行数/窗口上限（防巨量 SQL 与全内存导出，异构复审 P1-4） */
    public static final int MAX_ROWS = 50;
    public static final int MAX_WINDOW_DAYS = 366;

    private List<Row> parseRows(String rowsJson) {
        if (rowsJson.length() > 4096) {
            throw new BusinessException(400, "rows_json 超长（>4096 字符）");
        }
        List<Row> rows;
        try {
            rows = objectMapper.readValue(rowsJson, new TypeReference<List<Row>>() {
            });
        } catch (Exception e) {
            throw new BusinessException(400, "rows_json 非法: " + e.getMessage());
        }
        if (rows == null || rows.isEmpty()) {
            throw new BusinessException(400, "报表至少需要一行指标");
        }
        if (rows.size() > MAX_ROWS) {
            throw new BusinessException(400, "报表行数最多 " + MAX_ROWS);
        }
        for (Row r : rows) {
            if (r.ref() == null || r.ref().isBlank() || !r.ref().matches("[a-zA-Z0-9_.]{1,64}")) {
                throw new BusinessException(400, "行指标名非法: " + r.ref());
            }
            if (r.label() == null || r.label().isBlank()) {
                throw new BusinessException(400, "行显示名不能为空");
            }
            if (r.agg() != null && !java.util.Set.of("SUM", "AVG", "DELTA").contains(r.agg())) {
                throw new BusinessException(400, "聚合仅支持 SUM/AVG/DELTA（DELTA=表码日增量）: " + r.agg());
            }
        }
        return rows;
    }

    private void validate(ReportTemplate req) {
        if (req.getSiteId() == null) {
            throw new BusinessException("站点不能为空");
        }
        if (req.getName() == null || req.getName().isBlank() || req.getName().length() > 128) {
            throw new BusinessException("模板名须为 1-128 字");
        }
        if (req.getRowsJson() == null || req.getRowsJson().isBlank()) {
            throw new BusinessException("报表行不能为空");
        }
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
