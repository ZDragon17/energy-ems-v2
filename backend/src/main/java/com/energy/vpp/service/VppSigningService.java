package com.energy.vpp.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.vpp.dto.SigningRequest;
import com.energy.vpp.entity.VppDispatch;
import com.energy.vpp.entity.VppSettlement;
import com.energy.vpp.entity.VppSigning;
import com.energy.vpp.mapper.VppDispatchMapper;
import com.energy.vpp.mapper.VppSettlementMapper;
import com.energy.vpp.mapper.VppSigningMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;

/**
 * VPP 签约服务。
 */
@Service
@RequiredArgsConstructor
public class VppSigningService {

    /** 结算有效版本标识（与 VppSettlement.lifecycle 同口径） */
    private static final String LIFECYCLE_CURRENT = "current";

    /** 签约合法状态：结算入口仅认可这两个值（VppSettlementService 同口径白名单） */
    private static final Set<String> LEGAL_STATUSES = Set.of("signed", "terminated");

    private final VppSigningMapper vppSigningMapper;
    private final VppDispatchMapper vppDispatchMapper;
    private final VppSettlementMapper vppSettlementMapper;

    /**
     * 创建签约。
     *
     * @param req 请求
     * @return 签约
     */
    public VppSigning create(SigningRequest req) {
        if (req.getSiteId() == null || req.getAdjustableKw() == null) {
            throw new BusinessException("siteId / adjustableKw 不能为空");
        }
        // 可调容量直接驱动结算金额：必须 > 0，否则会结算出负数补偿
        if (req.getAdjustableKw().signum() <= 0) {
            throw new BusinessException("adjustableKw 必须 > 0");
        }
        // 可调容量直接驱动结算金额，站点必须在对端可见范围内
        TenantContext.assertSiteVisible(req.getSiteId());
        validateStatus(req.getStatus());
        validateDateRange(req.getStartDate(), req.getEndDate());
        VppSigning s = new VppSigning();
        s.setTenantId(currentTenantId());
        s.setSiteId(req.getSiteId());
        s.setAdjustableKw(req.getAdjustableKw());
        s.setCapacityPricePerKw(req.getCapacityPricePerKw());
        s.setEnergyPricePerKwh(req.getEnergyPricePerKwh());
        s.setStartDate(req.getStartDate());
        s.setEndDate(req.getEndDate());
        s.setStatus(req.getStatus() == null ? "signed" : req.getStatus());
        vppSigningMapper.insert(s);
        return s;
    }

    /**
     * 更新签约。
     *
     * @param id  签约ID
     * @param req 请求
     * @return 签约
     */
    public VppSigning update(Long id, SigningRequest req) {
        VppSigning s = mustGet(id);
        // 旧值校验防行枚举；新值校验防"改挂他租户站点"绕过（复审验证轮 P1）
        TenantContext.assertSiteVisible(s.getSiteId());
        if (req.getSiteId() != null) {
            TenantContext.assertSiteVisible(req.getSiteId());
        }
        // 旧客户端 PUT status=terminated：409 引导到专用解约入口（无生效日期，不猜今天/endDate；
        // 已解约签约同样拒绝——重复解约语义由 POST /terminate 的生效日幂等承接）
        if ("terminated".equals(req.getStatus())) {
            throw new BusinessException(409,
                    "解约需通过 POST /api/vpp/signings/" + id + "/terminate 提供生效日期与原因");
        }
        // 已解约签约不可经普通编辑改回 signed（否则与已登记解约日矛盾）
        if ("terminated".equals(s.getStatus()) && "signed".equals(req.getStatus())) {
            throw new BusinessException(409, "已解约签约不可改回 signed，如需恢复请另走人工确认");
        }
        validateStatus(req.getStatus());
        // 非 HTTP 调用可只更新一端日期；按实际保留的另一端校验，避免单边更新造成倒挂。
        validateDateRange(req.getStartDate() == null ? s.getStartDate() : req.getStartDate(),
                req.getEndDate() == null ? s.getEndDate() : req.getEndDate());
        s.setSiteId(req.getSiteId());
        // 可调容量直接驱动结算金额：显式传入时必须 > 0（与创建同款兜底）
        if (req.getAdjustableKw() != null && req.getAdjustableKw().signum() <= 0) {
            throw new BusinessException("adjustableKw 必须 > 0");
        }
        s.setAdjustableKw(req.getAdjustableKw());
        // 单价为可选字段：仅显式传入才覆盖，防止前端接入前一次无单价 update 抹掉已有签约价
        if (req.getCapacityPricePerKw() != null) {
            s.setCapacityPricePerKw(req.getCapacityPricePerKw());
        }
        if (req.getEnergyPricePerKwh() != null) {
            s.setEnergyPricePerKwh(req.getEnergyPricePerKwh());
        }
        s.setStartDate(req.getStartDate());
        s.setEndDate(req.getEndDate());
        if (req.getStatus() != null) {
            s.setStatus(req.getStatus());
        }
        vppSigningMapper.updateById(s);
        return s;
    }

    /**
     * 解约：登记生效日期（自该日 00:00 起无效，最后有效日为其前一天）。
     *
     * <p>行锁保证同日期重试幂等；不同日期 409。已有有效结算与解约生效日冲突时拒绝
     * （不隐式冲正，须走显式结算更正）。历史 terminated 且日期未知的记录不可经本接口
     * 猜测日期，只能查询历史。</p>
     *
     * @param id            签约ID
     * @param effectiveDate 解约生效日
     * @param reason        解约原因 1..255 字符
     * @return 更新后的签约
     */
    @Transactional
    public VppSigning terminate(Long id, LocalDate effectiveDate, String reason) {
        VppSigning s = vppSigningMapper.selectForUpdate(id);
        if (s == null) {
            throw new BusinessException(404, "VPP 签约不存在");
        }
        TenantContext.assertSiteVisible(s.getSiteId());
        if (effectiveDate == null) {
            throw new BusinessException(400, "effectiveDate 不能为空");
        }
        if (reason == null || reason.isBlank() || reason.length() > 255) {
            throw new BusinessException(400, "reason 必须 1..255 字符");
        }
        if (s.getStartDate() != null && !effectiveDate.isAfter(s.getStartDate())) {
            throw new BusinessException(400, "解约生效日须在起约之后");
        }
        if (effectiveDate.isAfter(LocalDate.now())) {
            throw new BusinessException(400, "暂不支持未来预约解约");
        }
        if ("terminated".equals(s.getStatus())) {
            if (s.getTerminationEffectiveDate() == null) {
                throw new BusinessException(409,
                        "该签约为历史终止且未登记生效日，日期待核实，不可通过本接口猜测变更");
            }
            if (!s.getTerminationEffectiveDate().equals(effectiveDate)) {
                throw new BusinessException(409, "该签约已解约，生效日 "
                        + s.getTerminationEffectiveDate() + " 与请求日期冲突");
            }
            // 同日期重试幂等：不重复写入、不改动其他字段
            return s;
        }
        // 已有有效结算且月份落在解约生效月及之后：静默解约会与凭据冲突，必须走更正链
        String termMonth = YearMonth.from(effectiveDate).toString();
        Long conflicts = vppSettlementMapper.selectCount(new LambdaQueryWrapper<VppSettlement>()
                .eq(VppSettlement::getSigningId, id)
                .eq(VppSettlement::getLifecycle, LIFECYCLE_CURRENT)
                .ge(VppSettlement::getPeriod, termMonth));
        if (conflicts != null && conflicts > 0) {
            throw new BusinessException(409,
                    "存在已结算月份与解约生效日冲突，不能静默冲正；请先走结算更正流程");
        }
        s.setStatus("terminated");
        s.setTerminationEffectiveDate(effectiveDate);
        vppSigningMapper.updateById(s);
        return s;
    }

    /**
     * 删除签约：存在调度/结算历史时禁止物理删除（保留可追溯证据）。
     *
     * @param id 签约ID
     */
    public void delete(Long id) {
        VppSigning s = mustGet(id);
        TenantContext.assertSiteVisible(s.getSiteId());
        Long dispatches = vppDispatchMapper.selectCount(new LambdaQueryWrapper<VppDispatch>()
                .eq(VppDispatch::getSigningId, id));
        Long settlements = vppSettlementMapper.selectCount(new LambdaQueryWrapper<VppSettlement>()
                .eq(VppSettlement::getSigningId, id));
        if ((dispatches != null && dispatches > 0) || (settlements != null && settlements > 0)) {
            throw new BusinessException(409, "签约存在调度/结算历史，禁止删除");
        }
        vppSigningMapper.deleteById(id);
    }

    /**
     * 列表查询。
     *
     * <p>站点可见性（与 dispatch/settlement list 同款 fail-closed）：
     * 显式 siteId 须可见（否则 403）；不传 siteId 时按可见站点集合过滤，
     * 空集合（已设置但未绑定站点）返回空而非全量。</p>
     *
     * @param siteId 站点ID，可空
     * @return 签约列表
     */
    public List<VppSigning> list(Long siteId) {
        LambdaQueryWrapper<VppSigning> q = new LambdaQueryWrapper<>();
        if (siteId != null) {
            TenantContext.assertSiteVisible(siteId);
            q.eq(VppSigning::getSiteId, siteId);
        } else {
            java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                if (visible.isEmpty()) {
                    return List.of();
                }
                q.in(VppSigning::getSiteId, visible);
            }
        }
        q.orderByDesc(VppSigning::getId);
        return vppSigningMapper.selectList(q);
    }

    /**
     * 按ID查询（站点必须在可见范围内）。
     *
     * @param id 签约ID
     * @return 签约
     */
    public VppSigning get(Long id) {
        VppSigning s = mustGet(id);
        TenantContext.assertSiteVisible(s.getSiteId());
        return s;
    }

    /**
     * 签约状态白名单校验：结算入口（VppSettlementService）仅认可 signed / terminated，
     * 其余值入库即产生「可补录调度却永不可结算」的悬空签约，创建/更新时统一 400 拒绝。
     */
    private static void validateStatus(String status) {
        if (status != null && !LEGAL_STATUSES.contains(status)) {
            throw new BusinessException(400, "status 仅支持 signed / terminated: " + status);
        }
    }

    /** 签约期间倒挂会导致调度无有效日期；结算仅按月份校验，入库前统一拦截。 */
    private static void validateDateRange(LocalDate startDate, LocalDate endDate) {
        if (startDate != null && endDate != null && endDate.isBefore(startDate)) {
            throw new BusinessException(400, "endDate 不能早于 startDate: "
                    + startDate + " ~ " + endDate);
        }
    }

    private VppSigning mustGet(Long id) {
        VppSigning s = vppSigningMapper.selectById(id);
        if (s == null) {
            throw new BusinessException(404, "VPP 签约不存在");
        }
        return s;
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
