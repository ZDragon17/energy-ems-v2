package com.energy.billing.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.billing.engine.mapper.BillingPeriodMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 多账期服务（M3.2）：自然月/计费月/结算月三型并行，
 * 状态机 draft → reviewing → confirmed → locked（锁定后仅可冲正）。
 *
 * <p>锁定语义：locked 账期内的日账单不可再被补算覆盖
 * （BillingJobService 执行前查账期锁）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BillingPeriodService {

    /** 合法状态流转表 */
    private static final Map<String, Set<String>> TRANSITIONS = Map.of(
            "draft", Set.of("reviewing", "confirmed"),
            "reviewing", Set.of("confirmed", "draft"),
            "confirmed", Set.of("locked", "draft"),
            "locked", Set.of("reversed"),
            "reversed", Set.of());

    private final BillingPeriodMapper periodMapper;
    private final JdbcTemplate jdbcTemplate;

    /** 账单写入与封账共享同一把事务锁，覆盖首次创建账期之前的窗口。 */
    public Long lockSite(Long siteId) {
        TenantContext.assertSiteVisible(siteId);
        List<Long> tenants = jdbcTemplate.queryForList(
                "SELECT tenant_id FROM site WHERE id = ? AND deleted = 0 FOR UPDATE", Long.class, siteId);
        Long current = TenantContext.getTenantId();
        if (tenants.isEmpty() || (current != null && !TenantContext.isCrossTenant()
                && !current.equals(tenants.getFirst()))) {
            throw new BusinessException(404, "站点不存在: " + siteId);
        }
        return tenants.getFirst();
    }

    /**
     * 建账期（幂等：同站点同型同起始已存在则返回既有）。
     *
     * @param siteId  站点
     * @param type    natural_month / billing_month / settlement_month
     * @param start   起始日
     * @param end     结束日
     * @return 账期
     */
    @Transactional
    public BillingPeriod create(Long siteId, String type, LocalDate start, LocalDate end) {
        if (start == null || end == null || !start.isBefore(end)) {
            throw new BusinessException("账期起止非法");
        }
        Long tenant = lockSite(siteId);
        BillingPeriod exist = periodMapper.selectOne(
                new LambdaQueryWrapper<BillingPeriod>()
                        .eq(BillingPeriod::getSiteId, siteId)
                        .eq(BillingPeriod::getPeriodType, type)
                        .eq(BillingPeriod::getPeriodStart, start));
        if (exist != null) {
            return exist;
        }
        BillingPeriod p = new BillingPeriod();
        p.setSiteId(siteId);
        p.setTenantId(tenant);
        p.setPeriodType(type);
        p.setPeriodStart(start);
        p.setPeriodEnd(end);
        p.setStatus("draft");
        periodMapper.insert(p);
        return p;
    }

    /**
     * 状态流转（校验合法迁移）。
     *
     * @param periodId 账期ID
     * @param to       目标状态
     * @return 更新后账期
     */
    @Transactional
    public BillingPeriod transition(Long periodId, String to) {
        lockSite(mustGet(periodId).getSiteId());
        BillingPeriod p = periodMapper.selectOne(new LambdaQueryWrapper<BillingPeriod>()
                .eq(BillingPeriod::getId, periodId).last("FOR UPDATE"));
        if (p == null) {
            throw new BusinessException(404, "账期不存在: " + periodId);
        }
        Set<String> allowed = TRANSITIONS.get(p.getStatus());
        if (allowed == null || !allowed.contains(to)) {
            throw new BusinessException(
                    "非法状态流转: " + p.getStatus() + " → " + to);
        }
        p.setStatus(to);
        p.setUpdateTime(java.time.LocalDateTime.now());
        periodMapper.updateById(p);
        return p;
    }

    @Transactional
    public BillingPeriod lockMonth(Long siteId, YearMonth month) {
        BillingPeriod period = create(siteId, "natural_month", month.atDay(1), month.atEndOfMonth());
        if (!month.atEndOfMonth().equals(period.getPeriodEnd()) || "reversed".equals(period.getStatus())) {
            throw new BusinessException(409, "既有账期的范围或状态不能封账: " + month);
        }
        if ("locked".equals(period.getStatus())) {
            return period;
        }
        // Phase 1.3 计量完整性守卫：当月该站点若发生过遥测丢弃，说明被计量的时段
        // 源数据不完整，金额不可信——拒绝封账并提示（与"计量不完整拒出日账单"同口径）。
        // 用 JdbcTemplate 直查，不引入 billing→device 模块依赖（与 periodLocked 同模式）。
        Long dropped = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(dropped), 0) FROM telemetry_drop_log "
                        + "WHERE site_id = ? AND drop_date BETWEEN ? AND ?",
                Long.class, siteId, java.sql.Date.valueOf(month.atDay(1)),
                java.sql.Date.valueOf(month.atEndOfMonth()));
        if (dropped != null && dropped > 0) {
            throw new BusinessException(409,
                    "该月存在 " + dropped + " 帧遥测丢弃，计量数据不完整，请先补齐并重算后再封账: " + month);
        }
        if (!"confirmed".equals(period.getStatus())) {
            transition(period.getId(), "confirmed");
        }
        return transition(period.getId(), "locked");
    }

    /**
     * 日期是否落在某站点的锁定账期内（补算防写判定）。
     *
     * @param siteId 站点
     * @param date   账单日
     * @return true=该日属 locked 账期，禁止补算
     */
    public boolean isLocked(Long siteId, LocalDate date) {
        return isLocked(siteId, date, date);
    }

    public boolean isLocked(Long siteId, LocalDate start, LocalDate end) {
        return periodMapper.exists(
                new LambdaQueryWrapper<BillingPeriod>()
                        .eq(BillingPeriod::getSiteId, siteId)
                        .eq(BillingPeriod::getStatus, "locked")
                        .le(BillingPeriod::getPeriodStart, end)
                        .ge(BillingPeriod::getPeriodEnd, start));
    }

    private BillingPeriod mustGet(Long id) {
        BillingPeriod p = periodMapper.selectById(id);
        if (p == null) {
            throw new BusinessException(404, "账期不存在: " + id);
        }
        return p;
    }

}
