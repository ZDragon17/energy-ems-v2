package com.energy.billing.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.billing.engine.mapper.BillingPeriodMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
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

    /**
     * 建账期（幂等：同站点同型同起始已存在则返回既有）。
     *
     * @param siteId  站点
     * @param type    natural_month / billing_month / settlement_month
     * @param start   起始日
     * @param end     结束日
     * @return 账期
     */
    public BillingPeriod create(Long siteId, String type, LocalDate start, LocalDate end) {
        if (start == null || end == null || !start.isBefore(end)) {
            throw new BusinessException("账期起止非法");
        }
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
        p.setTenantId(currentTenantId());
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
    public BillingPeriod transition(Long periodId, String to) {
        BillingPeriod p = mustGet(periodId);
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

    /**
     * 日期是否落在某站点的锁定账期内（补算防写判定）。
     *
     * @param siteId 站点
     * @param date   账单日
     * @return true=该日属 locked 账期，禁止补算
     */
    public boolean isLocked(Long siteId, LocalDate date) {
        List<BillingPeriod> locked = periodMapper.selectList(
                new LambdaQueryWrapper<BillingPeriod>()
                        .eq(BillingPeriod::getSiteId, siteId)
                        .eq(BillingPeriod::getStatus, "locked")
                        .le(BillingPeriod::getPeriodStart, date)
                        .ge(BillingPeriod::getPeriodEnd, date));
        return !locked.isEmpty();
    }

    private BillingPeriod mustGet(Long id) {
        BillingPeriod p = periodMapper.selectById(id);
        if (p == null) {
            throw new BusinessException(404, "账期不存在: " + id);
        }
        return p;
    }

    /** 当前租户（上下文缺失回退 1L，与 ThingModelService 同款兜底） */
    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
