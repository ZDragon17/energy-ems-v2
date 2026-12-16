package com.energy.vpp.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.enterprise.service.BusinessLedgerService;
import com.energy.enterprise.service.DomainCapabilitySupport.SiteTenant;
import com.energy.vpp.dto.CorrectionDispatchInput;
import com.energy.vpp.dto.CorrectionPreviewRequest;
import com.energy.vpp.dto.CorrectionPreviewResult;
import com.energy.vpp.dto.CorrectionSubmitRequest;
import com.energy.vpp.entity.VppDispatch;
import com.energy.vpp.entity.VppSettlement;
import com.energy.vpp.entity.VppSigning;
import com.energy.vpp.mapper.VppDispatchMapper;
import com.energy.vpp.mapper.VppSettlementMapper;
import com.energy.vpp.mapper.VppSigningMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * VPP 结算服务。
 *
 * <p>G2-C 契约：结算为历史版本化数据（bill_version+lifecycle），同签约同周期仅一个
 * current；已结算月份的输入变更只能走显式更正（预览+提交），保留原版本与调度行。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VppSettlementService {

    /**
     * 口径声明（复审 X-04，勾稽专项）：VPP 电量补偿与收益账的套利收益、需量节省
     * <b>互不感知、可对同一物理放电三账各记一次</b>——VPP 响应时段放电可同时产出
     * 峰谷套利（收益账）、削峰需量节省（收益账）与 VPP 电量补偿（本账，0.5 元/kWh），
     * 无任何去重字段或排除规则。是否对「已纳入 VPP 响应的时段」停记套利/需量节省，
     * 属业务边界决策（见 TECH-DEBT 第三轮遗留批 X-04 行），接入方/报表消费方
     * 合计三账前必须先做边界确认。
     */

    /** 容量补偿单价：15 元/kW·月 */
    public static final BigDecimal CAPACITY_PRICE_PER_KW = new BigDecimal("15");

    /** 电量补偿单价：0.5 元/kWh */
    public static final BigDecimal ENERGY_PRICE_PER_KWH = new BigDecimal("0.5");

    /** 当前有效版本 */
    public static final String LIFECYCLE_CURRENT = "current";

    /** V80 预留：结算基线按调度填报值（当前唯一口径） */
    public static final String BASELINE_REPORTED = "reported";

    /** 历史版本（永久可查） */
    public static final String LIFECYCLE_SUPERSEDED = "superseded";

    /** 快照算法标识（只表达口径版本，不参与金额计算） */
    public static final String ALGORITHM_VERSION = "vpp-settlement-v1";

    /** 单次调度响应时长上限：24h（与调度录入同口径） */
    private static final BigDecimal MAX_DISPATCH_HOURS = new BigDecimal("24");

    private final VppSigningMapper vppSigningMapper;
    private final VppDispatchMapper vppDispatchMapper;
    private final VppSettlementMapper vppSettlementMapper;
    private final ObjectMapper objectMapper;
    private final BusinessLedgerService businessLedger;

    /**
     * 对某签约在指定月份做首结。
     *
     * <p>只结算已结束月份；同签约同周期已有 current 版本时 409（不覆盖、不自动增版）。
     * 与补录/修订/解约共用父签约行锁串行化。</p>
     *
     * @param signingId 签约ID
     * @param period    结算周期 yyyy-MM；空则取上一自然月
     * @return 结算记录
     */
    @Transactional
    public VppSettlement settle(Long signingId, String period) {
        VppSigning signing = vppSigningMapper.selectForUpdate(signingId);
        if (signing == null) {
            throw new BusinessException(404, "VPP 签约不存在");
        }
        // 结算金额按签约生成：站点必须在可见范围内（防跨站发起结算）
        TenantContext.assertSiteVisible(signing.getSiteId());
        // 解约不封死终止前合法月份：terminated 且有生效日时按有效区间判断；
        // 历史 terminated 缺生效日则无法判定有效月，仅可查询历史、不补建凭据
        if ("terminated".equals(signing.getStatus())
                && signing.getTerminationEffectiveDate() == null) {
            throw new BusinessException(409,
                    "该签约为历史终止且未登记生效日，有效月无法判定，仅可查询历史");
        }
        if (!"signed".equals(signing.getStatus()) && !"terminated".equals(signing.getStatus())) {
            throw new BusinessException(409, "签约状态不可结算: " + signing.getStatus());
        }
        if (period == null || period.isBlank()) {
            period = YearMonth.now().minusMonths(1).toString();
        }
        YearMonth settleMonth = parsePeriod(period);
        // 只结算已结束月份：当月尚未结束，金额会被月中补录改写
        if (!settleMonth.isBefore(YearMonth.now())) {
            throw new BusinessException(409, "只能结算已结束月份: " + period);
        }
        // 有效区间 [startDate, min(endDate, 解约生效日-1)]；月中容量仍按整月口径，不做按天折算
        LocalDate validThrough = effectiveEnd(signing);
        YearMonth startMonth = signing.getStartDate() == null ? null : YearMonth.from(signing.getStartDate());
        YearMonth endMonth = validThrough == null ? null : YearMonth.from(validThrough);
        if (startMonth != null && settleMonth.isBefore(startMonth)
                || endMonth != null && settleMonth.isAfter(endMonth)) {
            throw new BusinessException(400, "结算期间 " + period + " 不在签约有效区间内: ["
                    + signing.getStartDate() + ", " + validThrough + "]");
        }

        // 幂等/状态：同签约同周期已有 current 结算则拒绝覆盖，指向显式更正
        Long current = vppSettlementMapper.selectCount(new LambdaQueryWrapper<VppSettlement>()
                .eq(VppSettlement::getSigningId, signingId)
                .eq(VppSettlement::getPeriod, period)
                .eq(VppSettlement::getLifecycle, LIFECYCLE_CURRENT));
        if (current != null && current > 0) {
            throw new BusinessException(409, "该签约 " + period
                    + " 已结算, 重复结算不覆盖历史; 如需修订请走 POST /api/vpp/settlements/{id}/corrections");
        }

        // 结算单价随签约走（V14 行级单价）；历史签约无单价时回退旧固定价并留 warn 供对账
        BigDecimal capacityPrice = signing.getCapacityPricePerKw();
        BigDecimal energyPrice = signing.getEnergyPricePerKwh();
        String priceSource = "signing";
        if (capacityPrice == null || energyPrice == null) {
            priceSource = "fallback";
            log.warn("VPP 结算签约缺行级单价, 回退旧固定价 15/0.5 (历史签约兼容): signingId={}, "
                            + "capacityPrice={}, energyPrice={}",
                    signingId, capacityPrice, energyPrice);
        }
        if (capacityPrice == null) {
            capacityPrice = CAPACITY_PRICE_PER_KW;
        }
        if (energyPrice == null) {
            energyPrice = ENERGY_PRICE_PER_KWH;
        }

        BigDecimal capacityComp = signing.getAdjustableKw()
                .multiply(capacityPrice)
                .setScale(2, RoundingMode.HALF_UP);

        List<VppDispatch> dispatches = monthDispatches(signingId, period).stream()
                .filter(d -> !Boolean.TRUE.equals(d.getVoided()))
                .toList();
        BigDecimal energyKwh = sumKwh(dispatches);
        BigDecimal energyComp = energyKwh.multiply(energyPrice)
                .setScale(2, RoundingMode.HALF_UP);

        BigDecimal total = capacityComp.add(energyComp).setScale(2, RoundingMode.HALF_UP);

        String snapshot = buildSettlementSnapshot(signing, period, validThrough,
                capacityPrice, energyPrice, priceSource, energyKwh, dispatches);

        // 所用单价落日志供对账（金额对账卡点：结算金额可追溯至单价来源）
        log.info("VPP 结算: signingId={} period={} capacityPrice={} energyPrice={} source={} "
                        + "adjustableKw={} energyKwh={} capacityComp={} energyComp={} total={}",
                signingId, period, capacityPrice, energyPrice, priceSource,
                signing.getAdjustableKw(), energyKwh, capacityComp, energyComp, total);

        VppSettlement s = new VppSettlement();
        s.setSigningId(signingId);
        s.setPeriod(period);
        s.setCapacityCompensation(capacityComp);
        s.setEnergyCompensation(energyComp);
        s.setTotal(total);
        s.setCapacityPriceUsed(capacityPrice);
        s.setEnergyPriceUsed(energyPrice);
        s.setPriceSource(priceSource);
        // V80 预留：结算基线当前恒按调度填报值（reported）；实测基线（metered）
        // 算法落地后从此处区分，报表口径见 inputSnapshot.algo。
        s.setBaselineSource(BASELINE_REPORTED);
        s.setBillVersion(1);
        s.setLifecycle(LIFECYCLE_CURRENT);
        s.setInputSnapshot(snapshot);
        s.setCreatedAt(LocalDateTime.now());
        s.setOperatorId(TenantContext.getUserId());
        try {
            vppSettlementMapper.insert(s);
        } catch (DuplicateKeyException e) {
            // 预检与插入之间被并发结算：唯一索引兜底，输家给业务语义而非裸 500
            throw new BusinessException(409, "该签约 " + period + " 已被并发结算, 请刷新后查看");
        }
        businessLedger.settleVpp(siteOf(signing), s.getId(), s.getPeriod(), s.getTotal());
        return s;
    }

    /**
     * 按签约查询结算记录（默认只返回 current 版本）；历史版本走 {@link #versions}。
     *
     * @param signingId 签约ID
     * @return 记录列表
     */
    public List<VppSettlement> list(Long signingId) {
        LambdaQueryWrapper<VppSettlement> q = new LambdaQueryWrapper<>();
        if (signingId != null) {
            VppSigning signing = vppSigningMapper.selectById(signingId);
            if (signing == null) {
                throw new BusinessException(404, "VPP 签约不存在");
            }
            TenantContext.assertSiteVisible(signing.getSiteId());
            q.eq(VppSettlement::getSigningId, signingId);
        } else {
            java.util.Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                if (visible.isEmpty()) {
                    return List.of();
                }
                List<Long> signingIds = vppSigningMapper.selectList(
                                new LambdaQueryWrapper<VppSigning>().in(VppSigning::getSiteId, visible))
                        .stream().map(VppSigning::getId).toList();
                if (signingIds.isEmpty()) {
                    return List.of();
                }
                q.in(VppSettlement::getSigningId, signingIds);
            }
        }
        q.eq(VppSettlement::getLifecycle, LIFECYCLE_CURRENT);
        q.orderByDesc(VppSettlement::getId);
        return vppSettlementMapper.selectList(q);
    }

    /**
     * 查询同签约同周期的全部历史版本（权限经 signing→site 校验），按 billVersion 降序。
     *
     * @param settlementId 任意一个版本ID
     * @return 同签约同周期的版本列表
     */
    public List<VppSettlement> versions(Long settlementId) {
        VppSettlement target = vppSettlementMapper.selectById(settlementId);
        if (target == null) {
            throw new BusinessException(404, "VPP 结算不存在");
        }
        VppSigning signing = vppSigningMapper.selectById(target.getSigningId());
        if (signing == null) {
            throw new BusinessException(404, "VPP 签约不存在");
        }
        TenantContext.assertSiteVisible(signing.getSiteId());
        return vppSettlementMapper.selectList(new LambdaQueryWrapper<VppSettlement>()
                .eq(VppSettlement::getSigningId, target.getSigningId())
                .eq(VppSettlement::getPeriod, target.getPeriod())
                .orderByDesc(VppSettlement::getBillVersion));
    }

    /**
     * 结算更正预览：只读计算，不写业务表；返回输入指纹与新旧差额。
     *
     * @param settlementId 目标 current 结算ID
     * @param req          预览请求
     * @return 预览结果
     */
    public CorrectionPreviewResult preview(Long settlementId, CorrectionPreviewRequest req) {
        VppSettlement current = loadCurrent(settlementId);
        requireSigning(current.getSigningId());
        CorrectionPlan plan = planCorrection(current, req.getAdditions(), req.getVoidDispatchIds());
        plan.reason = req.getReason();
        return toPreview(current, plan);
    }

    /**
     * 结算更正提交：同一事务内重校指纹/版本、父签约行锁、旧 current 置 superseded、
     * 补录/冲销调度行、插入新 current 版本原子提交。
     *
     * <p>重复 requestId 且内容一致返回同一新版本；内容不一致 409。并发下最多一个 current。</p>
     *
     * @param settlementId 目标 current 结算ID
     * @param req          提交请求
     * @return 新 current 版本
     */
    @Transactional
    public VppSettlement correct(Long settlementId, CorrectionSubmitRequest req) {
        VppSettlement initial = vppSettlementMapper.selectById(settlementId);
        if (initial == null) {
            throw new BusinessException(404, "VPP 结算不存在");
        }
        VppSigning signing = vppSigningMapper.selectForUpdate(initial.getSigningId());
        if (signing == null) {
            throw new BusinessException(404, "VPP 签约不存在");
        }
        TenantContext.assertSiteVisible(signing.getSiteId());

        UUID requestId = parseRequestId(req.getRequestId());

        // 幂等：同一 requestId 已生成过版本 → 同内容返回同一新单，不同内容 409
        VppSettlement already = findByRequestId(requestId);
        if (already != null) {
            if (sameCorrection(already, initial.getSigningId(), initial.getPeriod(), req)) {
                return already;
            }
            throw new BusinessException(409, "requestId 已用于不同内容的修订");
        }

        VppSettlement current = vppSettlementMapper.selectById(settlementId);
        if (current == null) {
            throw new BusinessException(404, "VPP 结算不存在");
        }
        if (!LIFECYCLE_CURRENT.equals(current.getLifecycle())) {
            throw new BusinessException(409, "该结算版本已被修订, 请基于 current 版本提交");
        }
        if (req.getExpectedVersion() == null
                || !req.getExpectedVersion().equals(current.getBillVersion())) {
            throw new BusinessException(409, "版本冲突: 当前版本为 " + current.getBillVersion());
        }

        CorrectionPlan plan = planCorrection(current, req.getAdditions(), req.getVoidDispatchIds());
        // 服务层兜底校验：HTTP 层 @Size(max=255) 只在经 Controller 时生效，
        // 内部调用/未来新入口绕过 Bean Validation 时由这里拦截（与 terminate 同口径）
        if (req.getReason() == null || req.getReason().isBlank() || req.getReason().length() > 255) {
            throw new BusinessException(400, "reason 必须 1..255 字符");
        }
        plan.reason = req.getReason();
        if (req.getInputFingerprint() == null
                || !req.getInputFingerprint().equalsIgnoreCase(plan.fingerprint)) {
            throw new BusinessException(409, "inputFingerprint 与本次输入不一致, 请重新预览");
        }

        // 旧 current → superseded（部分唯一索引保证同周期最多一个 current）
        current.setLifecycle(LIFECYCLE_SUPERSEDED);
        vppSettlementMapper.updateById(current);

        // 冲销：保留原调度行，仅置 voided=true
        for (VppDispatch d : plan.voidedDispatches) {
            d.setVoided(true);
            vppDispatchMapper.updateById(d);
        }

        // 补录：写入调度行（与结算版本同事务原子提交），供后续修订继续累计
        List<VppDispatch> inserted = new ArrayList<>();
        for (CorrectionDispatchInput addition : plan.additions) {
            VppDispatch d = new VppDispatch();
            d.setSigningId(current.getSigningId());
            d.setDispatchDate(addition.getDispatchDate());
            d.setReductionKw(addition.getReductionKw());
            d.setHours(addition.getHours());
            d.setVoided(false);
            vppDispatchMapper.insert(d);
            inserted.add(d);
        }

        List<VppDispatch> includedAfter = new ArrayList<>(plan.includedDispatches);
        includedAfter.addAll(inserted);
        String snapshot = buildCorrectionSnapshot(current, plan, includedAfter);

        VppSettlement next = new VppSettlement();
        next.setSigningId(current.getSigningId());
        next.setPeriod(current.getPeriod());
        next.setCapacityCompensation(plan.newCapacityCompensation);
        next.setEnergyCompensation(plan.newEnergyCompensation);
        next.setTotal(plan.newTotal);
        // 沿原单快照单价：不因当前签约改价而重写历史价格
        next.setCapacityPriceUsed(current.getCapacityPriceUsed());
        next.setEnergyPriceUsed(current.getEnergyPriceUsed());
        next.setPriceSource(current.getPriceSource());
        next.setBaselineSource(current.getBaselineSource());
        next.setBillVersion(current.getBillVersion() + 1);
        next.setLifecycle(LIFECYCLE_CURRENT);
        next.setReversedOf(current.getId());
        next.setRequestId(requestId);
        next.setInputSnapshot(snapshot);
        next.setInputFingerprint(plan.fingerprint);
        next.setCorrectionReason(req.getReason());
        next.setCreatedAt(LocalDateTime.now());
        next.setOperatorId(TenantContext.getUserId());
        try {
            vppSettlementMapper.insert(next);
        } catch (DuplicateKeyException e) {
            // 父签约行锁已串行同签约写入；唯一索引兜底跨请求/跨签约的异常竞争
            throw new BusinessException(409, "并发修订冲突或 requestId 重复, 请刷新后重试");
        }
        businessLedger.correctVpp(siteOf(signing), current.getId(), next.getId(),
                next.getPeriod(), next.getCreatedAt().toLocalDate(), next.getTotal());
        log.info("VPP 结算更正: signingId={} period={} originalId={} originalVersion={} newId={} "
                        + "newVersion={} delta={} reason={}",
                current.getSigningId(), current.getPeriod(), current.getId(), current.getBillVersion(),
                next.getId(), next.getBillVersion(), plan.delta, req.getReason());
        return next;
    }

    /** 签约所属站点与租户（账务模块只收纯值，不收 VPP 实体）。 */
    private static SiteTenant siteOf(VppSigning signing) {
        return new SiteTenant(signing.getSiteId(), signing.getTenantId());
    }

    // ---------------------------------------------------------------------
    // 更正计算
    // ---------------------------------------------------------------------

    /**
     * 校验更正输入并计算新金额/指纹（预览与提交共用；不写库）。
     */
    private CorrectionPlan planCorrection(VppSettlement current,
                                          List<CorrectionDispatchInput> additions,
                                          List<Long> voidDispatchIds) {
        SnapshotView view = parseSnapshot(current);
        List<CorrectionDispatchInput> add = additions == null ? List.of() : additions;
        List<Long> voidIds = voidDispatchIds == null ? List.of() : voidDispatchIds;
        if (add.isEmpty() && voidIds.isEmpty()) {
            throw new BusinessException(400, "additions 与 voidDispatchIds 至少一项非空");
        }
        if (new HashSet<>(voidIds).size() != voidIds.size()) {
            throw new BusinessException(400, "voidDispatchIds 不能重复");
        }

        List<VppDispatch> monthRows = monthDispatches(current.getSigningId(), current.getPeriod());
        Map<Long, VppDispatch> byId = new LinkedHashMap<>();
        for (VppDispatch d : monthRows) {
            byId.put(d.getId(), d);
        }
        List<VppDispatch> voidedRows = new ArrayList<>();
        for (Long voidId : voidIds) {
            VppDispatch d = byId.get(voidId);
            if (d == null) {
                throw new BusinessException(400, "调度记录不存在或不属于该签约/月份: " + voidId);
            }
            if (Boolean.TRUE.equals(d.getVoided())) {
                throw new BusinessException(409, "调度记录已冲销: " + voidId);
            }
            voidedRows.add(d);
        }
        List<VppDispatch> included = monthRows.stream()
                .filter(d -> !Boolean.TRUE.equals(d.getVoided()))
                .filter(d -> !voidIds.contains(d.getId()))
                .toList();

        YearMonth period = YearMonth.parse(current.getPeriod());
        for (CorrectionDispatchInput addition : add) {
            if (addition.getDispatchDate() == null
                    || addition.getReductionKw() == null || addition.getHours() == null) {
                throw new BusinessException(400, "补录调度 dispatchDate/reductionKw/hours 不能为空");
            }
            if (addition.getReductionKw().signum() <= 0) {
                throw new BusinessException(400, "reductionKw 必须 > 0");
            }
            if (view.capacityKw != null && addition.getReductionKw().compareTo(view.capacityKw) > 0) {
                throw new BusinessException(400, "reductionKw 超过原结算快照可调容量: " + view.capacityKw + " kW");
            }
            if (addition.getHours().signum() <= 0) {
                throw new BusinessException(400, "hours 必须 > 0");
            }
            if (addition.getHours().compareTo(MAX_DISPATCH_HOURS) > 0) {
                throw new BusinessException(400, "hours 不能超过 " + MAX_DISPATCH_HOURS + " 小时");
            }
            if (!YearMonth.from(addition.getDispatchDate()).equals(period)) {
                throw new BusinessException(400, "补录调度日期必须与结算月份一致: " + current.getPeriod());
            }
            if (view.validFrom != null && addition.getDispatchDate().isBefore(view.validFrom)
                    || view.validThrough != null && addition.getDispatchDate().isAfter(view.validThrough)) {
                throw new BusinessException(400, "补录调度日期不在签约有效区间: ["
                        + view.validFrom + ", " + view.validThrough + "]");
            }
        }

        BigDecimal baseKwh = sumKwh(included);
        BigDecimal addKwh = BigDecimal.ZERO;
        for (CorrectionDispatchInput a : add) {
            addKwh = addKwh.add(a.getReductionKw().multiply(a.getHours()));
        }
        BigDecimal energyKwh = baseKwh.add(addKwh);
        BigDecimal newEnergyComp = energyKwh.multiply(view.energyPrice).setScale(2, RoundingMode.HALF_UP);
        // 更正只改调度输入：容量补偿沿原单金额，不按当前签约容量/单价重算
        BigDecimal newCapacityComp = current.getCapacityCompensation();
        BigDecimal newTotal = newCapacityComp.add(newEnergyComp).setScale(2, RoundingMode.HALF_UP);
        BigDecimal delta = newTotal.subtract(current.getTotal()).setScale(2, RoundingMode.HALF_UP);

        CorrectionPlan plan = new CorrectionPlan();
        plan.view = view;
        plan.additions = add;
        plan.voidIds = voidIds;
        plan.voidedDispatches = voidedRows;
        plan.includedDispatches = included;
        plan.energyKwh = energyKwh;
        plan.newCapacityCompensation = newCapacityComp;
        plan.newEnergyCompensation = newEnergyComp;
        plan.newTotal = newTotal;
        plan.delta = delta;
        plan.fingerprint = fingerprint(current.getSigningId(), current.getPeriod(), add, voidIds);
        return plan;
    }

    private CorrectionPreviewResult toPreview(VppSettlement current, CorrectionPlan plan) {
        CorrectionPreviewResult r = new CorrectionPreviewResult();
        r.setOriginalId(current.getId());
        r.setOriginalVersion(current.getBillVersion());
        r.setOriginalCapacityCompensation(current.getCapacityCompensation());
        r.setOriginalEnergyCompensation(current.getEnergyCompensation());
        r.setOriginalTotal(current.getTotal());
        r.setNewCapacityCompensation(plan.newCapacityCompensation);
        r.setNewEnergyCompensation(plan.newEnergyCompensation);
        r.setNewTotal(plan.newTotal);
        r.setDelta(plan.delta);
        r.setInputFingerprint(plan.fingerprint);
        r.setInputSnapshot(buildCorrectionSnapshot(current, plan, plan.includedDispatches));
        r.setDispatchInputs(dispatchInputMaps(plan.includedDispatches, plan.additions));
        r.setVoidedDispatchIds(plan.voidIds);
        r.setAdditions(plan.additions);
        return r;
    }

    private String buildSettlementSnapshot(VppSigning signing, String period, LocalDate validThrough,
                                           BigDecimal capacityPrice, BigDecimal energyPrice,
                                           String priceSource, BigDecimal energyKwh,
                                           List<VppDispatch> dispatches) {
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("algorithmVersion", ALGORITHM_VERSION);
        snap.put("signingId", signing.getId());
        snap.put("period", period);
        snap.put("capacityKw", plain(signing.getAdjustableKw()));
        snap.put("validFrom", str(signing.getStartDate()));
        snap.put("validThrough", str(validThrough));
        snap.put("capacityPriceUsed", plain(capacityPrice));
        snap.put("energyPriceUsed", plain(energyPrice));
        snap.put("priceSource", priceSource);
        snap.put("energyKwh", plain(energyKwh));
        snap.put("dispatchInputs", dispatchInputMaps(dispatches, List.of()));
        return writeJson(snap);
    }

    private String buildCorrectionSnapshot(VppSettlement current, CorrectionPlan plan,
                                           List<VppDispatch> includedAfter) {
        Map<String, Object> snap = new LinkedHashMap<>();
        snap.put("algorithmVersion", ALGORITHM_VERSION);
        snap.put("signingId", current.getSigningId());
        snap.put("period", current.getPeriod());
        snap.put("capacityKw", plain(plan.view.capacityKw));
        snap.put("validFrom", str(plan.view.validFrom));
        snap.put("validThrough", str(plan.view.validThrough));
        snap.put("capacityPriceUsed", plain(current.getCapacityPriceUsed()));
        snap.put("energyPriceUsed", plain(current.getEnergyPriceUsed()));
        snap.put("priceSource", current.getPriceSource());
        snap.put("reversedOf", current.getId());
        snap.put("energyKwh", plain(plan.energyKwh));
        snap.put("dispatchInputs", dispatchInputMaps(includedAfter, plan.additions));
        snap.put("voidedDispatchIds", plan.voidIds);
        snap.put("correctionReason", plan.reason);
        return writeJson(snap);
    }

    private List<Map<String, Object>> dispatchInputMaps(List<VppDispatch> dispatches,
                                                        List<CorrectionDispatchInput> additions) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (VppDispatch d : dispatches) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.getId());
            m.put("source", "existing");
            m.put("dispatchDate", str(d.getDispatchDate()));
            m.put("reductionKw", plain(d.getReductionKw()));
            m.put("hours", plain(d.getHours()));
            out.add(m);
        }
        for (CorrectionDispatchInput a : sortedAdditions(additions)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("source", "addition");
            m.put("dispatchDate", str(a.getDispatchDate()));
            m.put("reductionKw", plain(a.getReductionKw()));
            m.put("hours", plain(a.getHours()));
            out.add(m);
        }
        return out;
    }

    /**
     * 输入指纹：SHA-256 over 规范化输入（签约/周期/补录/冲销），与数组顺序及小数尾零无关。
     */
    private String fingerprint(Long signingId, String period,
                               List<CorrectionDispatchInput> additions, List<Long> voidIds) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("signingId", signingId);
        input.put("period", period);
        List<Map<String, Object>> add = new ArrayList<>();
        for (CorrectionDispatchInput a : sortedAdditions(additions)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dispatchDate", str(a.getDispatchDate()));
            m.put("reductionKw", plain(a.getReductionKw()));
            m.put("hours", plain(a.getHours()));
            add.add(m);
        }
        input.put("additions", add);
        input.put("voidDispatchIds", voidIds.stream().sorted().toList());
        return sha256(writeJson(input));
    }

    private VppSettlement loadCurrent(Long settlementId) {
        VppSettlement current = vppSettlementMapper.selectById(settlementId);
        if (current == null) {
            throw new BusinessException(404, "VPP 结算不存在");
        }
        if (!LIFECYCLE_CURRENT.equals(current.getLifecycle())) {
            throw new BusinessException(409, "该结算版本已被修订, 请基于 current 版本操作");
        }
        return current;
    }

    private VppSigning requireSigning(Long signingId) {
        VppSigning signing = vppSigningMapper.selectById(signingId);
        if (signing == null) {
            throw new BusinessException(404, "VPP 签约不存在");
        }
        TenantContext.assertSiteVisible(signing.getSiteId());
        return signing;
    }

    private SnapshotView parseSnapshot(VppSettlement settlement) {
        if (settlement.getInputSnapshot() == null || settlement.getInputSnapshot().isBlank()) {
            throw new BusinessException(422, "该结算缺少输入快照，仅可查询历史，不能自动修订");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(settlement.getInputSnapshot());
        } catch (Exception e) {
            throw new BusinessException(422, "该结算输入快照不可解析，仅可查询历史，不能自动修订");
        }
        BigDecimal capacityKw = decimalOrNull(root, "capacityKw");
        BigDecimal energyPrice = settlement.getEnergyPriceUsed() != null
                ? settlement.getEnergyPriceUsed() : decimalOrNull(root, "energyPriceUsed");
        if (energyPrice == null) {
            throw new BusinessException(422, "该结算快照缺少电量单价证据，不能自动修订，请人工补证");
        }
        return new SnapshotView(capacityKw, energyPrice,
                dateOrNull(root, "validFrom"), dateOrNull(root, "validThrough"));
    }

    private VppSettlement findByRequestId(UUID requestId) {
        return vppSettlementMapper.selectOne(new LambdaQueryWrapper<VppSettlement>()
                .eq(VppSettlement::getRequestId, requestId));
    }

    private boolean sameCorrection(VppSettlement existing, Long signingId, String period,
                                   CorrectionSubmitRequest req) {
        if (!Objects.equals(existing.getSigningId(), signingId)
                || !Objects.equals(existing.getPeriod(), period)
                || existing.getInputFingerprint() == null
                || !existing.getInputFingerprint().equalsIgnoreCase(
                        fingerprint(signingId, period, req.getAdditions(), req.getVoidDispatchIds()))) {
            return false;
        }
        return Objects.equals(existing.getCorrectionReason(), req.getReason());
    }

    private List<VppDispatch> monthDispatches(Long signingId, String period) {
        YearMonth month = YearMonth.parse(period);
        return vppDispatchMapper.selectList(new LambdaQueryWrapper<VppDispatch>()
                        .eq(VppDispatch::getSigningId, signingId)
                        .orderByAsc(VppDispatch::getId))
                .stream()
                .filter(d -> d.getDispatchDate() != null
                        && YearMonth.from(d.getDispatchDate()).equals(month))
                .toList();
    }

    private static List<CorrectionDispatchInput> sortedAdditions(List<CorrectionDispatchInput> additions) {
        List<CorrectionDispatchInput> sorted = new ArrayList<>(additions);
        sorted.sort(Comparator
                .comparing(CorrectionDispatchInput::getDispatchDate,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(CorrectionDispatchInput::getReductionKw,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(CorrectionDispatchInput::getHours,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        return sorted;
    }

    private String writeJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("VPP 结算快照序列化失败", e);
        }
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("JDK 缺少 SHA-256", e);
        }
    }

    private static YearMonth parsePeriod(String period) {
        try {
            return YearMonth.parse(period);
        } catch (Exception e) {
            throw new BusinessException(400, "结算期间格式应为 yyyy-MM: " + period);
        }
    }

    private static UUID parseRequestId(String requestId) {
        try {
            return UUID.fromString(requestId);
        } catch (Exception e) {
            throw new BusinessException(400, "requestId 必须为 UUID: " + requestId);
        }
    }

    /** 签约最后有效日：min(endDate, 解约生效日-1)。 */
    private static LocalDate effectiveEnd(VppSigning signing) {
        LocalDate end = signing.getEndDate();
        LocalDate terminated = signing.getTerminationEffectiveDate();
        if (terminated == null) {
            return end;
        }
        LocalDate lastValid = terminated.minusDays(1);
        return end == null || lastValid.isBefore(end) ? lastValid : end;
    }

    private static BigDecimal sumKwh(List<VppDispatch> dispatches) {
        BigDecimal kwh = BigDecimal.ZERO;
        for (VppDispatch d : dispatches) {
            kwh = kwh.add(nz(d.getReductionKw()).multiply(nz(d.getHours())));
        }
        return kwh;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String plain(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }

    private static BigDecimal decimalOrNull(JsonNode root, String field) {
        JsonNode node = root.path(field);
        if (node.isMissingNode() || node.isNull() || node.asText().isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(node.asText());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LocalDate dateOrNull(JsonNode root, String field) {
        JsonNode node = root.path(field);
        if (node.isMissingNode() || node.isNull() || node.asText().isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(node.asText());
        } catch (Exception e) {
            return null;
        }
    }

    /** 原单快照中的计价/区间证据（更正只读这些，不反推价格）。 */
    private static final class SnapshotView {
        private final BigDecimal capacityKw;
        private final BigDecimal energyPrice;
        private final LocalDate validFrom;
        private final LocalDate validThrough;

        private SnapshotView(BigDecimal capacityKw, BigDecimal energyPrice,
                             LocalDate validFrom, LocalDate validThrough) {
            this.capacityKw = capacityKw;
            this.energyPrice = energyPrice;
            this.validFrom = validFrom;
            this.validThrough = validThrough;
        }
    }

    /** 更正计划：校验后的输入、金额与指纹（预览与提交共用）。 */
    private static final class CorrectionPlan {
        private SnapshotView view;
        private List<CorrectionDispatchInput> additions;
        private List<Long> voidIds;
        private List<VppDispatch> voidedDispatches;
        private List<VppDispatch> includedDispatches;
        private BigDecimal energyKwh;
        private BigDecimal newCapacityCompensation;
        private BigDecimal newEnergyCompensation;
        private BigDecimal newTotal;
        private BigDecimal delta;
        private String fingerprint;
        private String reason;
    }
}
