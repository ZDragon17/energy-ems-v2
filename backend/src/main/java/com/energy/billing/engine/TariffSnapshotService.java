package com.energy.billing.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.billing.engine.mapper.TariffSnapshotMapper;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.entity.TariffStep;
import com.energy.tariff.entity.TariffTouPeriod;
import com.energy.tariff.entity.TariffDemand;
import com.energy.tariff.mapper.TariffSchemeMapper;
import com.energy.tariff.mapper.TariffStepMapper;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import com.energy.tariff.mapper.TariffDemandMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

/**
 * 费率版本快照服务（M3.2）：账单生成时锁定费率全量快照，
 * 后续费率变更不影响历史账单复算口径。
 *
 * <p>快照内容：TOU 时段表 + 阶梯表 + 需量参数完整序列化。
 * 查询语义：账期日 D 的账单用「effective_date &le; D 的最新快照」——
 * 与 TariffQueryService.findEffectiveScheme 同口径，但读的是不可变快照。</p>
 */
@Service
@RequiredArgsConstructor
public class TariffSnapshotService {

    private final TariffSnapshotMapper snapshotMapper;
    private final TariffSchemeMapper schemeMapper;
    private final TariffTouPeriodMapper touMapper;
    private final TariffStepMapper stepMapper;
    private final TariffDemandMapper demandMapper;
    private final ObjectMapper objectMapper;

    /**
     * 为站点建当前生效方案的全量快照（幂等：同方案已快照则跳过）。
     *
     * @param siteId 站点
     * @return 快照实体
     */
    @Transactional
    public TariffVersionSnapshot snapshotCurrent(Long siteId) {
        return snapshotScheme(siteId, findEffectiveIncludingDefault(siteId, LocalDate.now()));
    }

    /**
     * 账单生成时的快照入口：优先取账期日已有快照；没有则按「账期日生效方案」
     * 现场补建。幂等：同方案只建一次。
     *
     * <p>已知口径边界（TECH-DEBT）：回溯生成快照时 effective_date 取方案自身值，
     * 若补的是「早于首个快照」的历史账期，快照落库后对所有 &ge; effectiveDate
     * 的账期可见——费率在快照之后又变过时，本快照不影响那些账期（它们有更晚
     * 的快照），但更早账期将共享本快照。追溯历史请配合 billVersion 递增。</p>
     *
     * @param siteId 站点
     * @param onDate 账期日
     * @return 账期日适用快照
     */
    @Transactional
    public TariffVersionSnapshot resolveSnapshot(Long siteId, LocalDate onDate) {
        TariffVersionSnapshot hit = findForDate(siteId, onDate);
        if (hit != null) {
            return hit;
        }
        return snapshotScheme(siteId, findEffectiveIncludingDefault(siteId, onDate));
    }

    /** 建方案快照（幂等：同方案已有快照直接返回） */
    private TariffVersionSnapshot snapshotScheme(Long siteId, TariffScheme scheme) {
        if (scheme == null) {
            throw new BusinessException(404, "站点无生效费率方案: " + siteId);
        }
        // 同方案已有快照 → 幂等返回
        TariffVersionSnapshot exist = snapshotMapper.selectOne(
                new LambdaQueryWrapper<TariffVersionSnapshot>()
                        .eq(TariffVersionSnapshot::getSiteId, siteId)
                        .eq(TariffVersionSnapshot::getSchemeId, scheme.getId())
                        .orderByDesc(TariffVersionSnapshot::getVersionNo)
                        .last("LIMIT 1"));
        if (exist != null) {
            return exist;
        }

        int nextVersion = snapshotMapper.selectList(
                        new LambdaQueryWrapper<TariffVersionSnapshot>()
                                .eq(TariffVersionSnapshot::getSiteId, siteId))
                .stream().mapToInt(TariffVersionSnapshot::getVersionNo).max().orElse(0) + 1;

        TariffVersionSnapshot snap = new TariffVersionSnapshot();
        snap.setSiteId(siteId);
        snap.setSchemeId(scheme.getId());
        snap.setVersionNo(nextVersion);
        snap.setSchemeCode(scheme.getName());
        snap.setEffectiveDate(scheme.getEffectiveDate());
        snap.setSnapshotJson(serialize(scheme));
        snapshotMapper.insert(snap);
        return snap;
    }

    /**
     * 账期日适用的快照（快照版 findEffectiveScheme）。
     *
     * @param siteId 站点
     * @param onDate 账期日
     * @return 快照；无则 null
     */
    public TariffVersionSnapshot findForDate(Long siteId, LocalDate onDate) {
        return snapshotMapper.selectOne(
                new LambdaQueryWrapper<TariffVersionSnapshot>()
                        .eq(TariffVersionSnapshot::getSiteId, siteId)
                        .le(TariffVersionSnapshot::getEffectiveDate, onDate)
                        .orderByDesc(TariffVersionSnapshot::getVersionNo)
                        .last("LIMIT 1"));
    }

    /** 站点专属方案优先，无则回退 siteId=0 默认方案（与 TariffQueryService 同口径） */
    private TariffScheme findEffectiveIncludingDefault(Long siteId, LocalDate onDate) {
        TariffScheme own = schemeMapper.selectList(
                        new LambdaQueryWrapper<TariffScheme>()
                                .eq(TariffScheme::getSiteId, siteId)
                                .le(TariffScheme::getEffectiveDate, onDate)
                                .orderByDesc(TariffScheme::getEffectiveDate)
                                .last("LIMIT 1"))
                .stream().findFirst().orElse(null);
        if (own != null) {
            return own;
        }
        return schemeMapper.selectList(
                        new LambdaQueryWrapper<TariffScheme>()
                                .eq(TariffScheme::getSiteId, 0L)
                                .le(TariffScheme::getEffectiveDate, onDate)
                                .orderByDesc(TariffScheme::getEffectiveDate)
                                .last("LIMIT 1"))
                .stream().findFirst().orElse(null);
    }

    /** 方案全量序列化：{mode, tou:[...], steps:[...], demand:{...}} */
    private String serialize(TariffScheme scheme) {
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("mode", scheme.getMode() == null ? "tou" : scheme.getMode());
            Long schemeId = scheme.getId();

            List<TariffTouPeriod> tous = touMapper.selectList(
                    new LambdaQueryWrapper<TariffTouPeriod>()
                            .eq(TariffTouPeriod::getSchemeId, schemeId)
                            .orderByAsc(TariffTouPeriod::getStartTime));
            ArrayNode touArr = root.putArray("tou");
            for (TariffTouPeriod p : tous) {
                ObjectNode n = touArr.addObject();
                n.put("type", p.getPeriodType());
                n.put("start", String.valueOf(p.getStartTime()));
                n.put("end", String.valueOf(p.getEndTime()));
                n.put("price", p.getPrice());
            }

            List<TariffStep> steps = stepMapper.selectList(
                    new LambdaQueryWrapper<TariffStep>()
                            .eq(TariffStep::getSchemeId, schemeId)
                            .orderByAsc(TariffStep::getUpperKwh));
            ArrayNode stepArr = root.putArray("steps");
            for (TariffStep s : steps) {
                ObjectNode n = stepArr.addObject();
                n.put("upperKwh", s.getUpperKwh());
                n.put("price", s.getPrice());
            }

            List<TariffDemand> demands = demandMapper.selectList(
                    new LambdaQueryWrapper<TariffDemand>()
                            .eq(TariffDemand::getSchemeId, schemeId));
            if (!demands.isEmpty()) {
                TariffDemand d = demands.get(0);
                ObjectNode dn = root.putObject("demand");
                dn.put("pricePerKw", d.getPricePerKw());
                dn.put("demandType", d.getDemandType());
            }
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new BusinessException("费率快照序列化失败: " + e.getMessage());
        }
    }
}
