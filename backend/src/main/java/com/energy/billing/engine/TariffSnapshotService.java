package com.energy.billing.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.billing.engine.mapper.TariffSnapshotMapper;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.engine.StepPrice;
import com.energy.tariff.engine.TariffPeriod;
import com.energy.tariff.entity.TariffScheme;
import com.energy.tariff.entity.TariffStep;
import com.energy.tariff.entity.TariffTouPeriod;
import com.energy.tariff.entity.TariffDemand;
import com.energy.tariff.mapper.TariffSchemeMapper;
import com.energy.tariff.mapper.TariffStepMapper;
import com.energy.tariff.mapper.TariffTouPeriodMapper;
import com.energy.tariff.mapper.TariffDemandMapper;
import com.energy.tariff.service.TariffSnapshotProvider;
import com.energy.tariff.service.TariffSnapshotView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 费率版本快照服务（M3.2）：账单生成时锁定费率全量快照，
 * 后续费率变更不影响历史账单复算口径。
 *
 * <p>快照内容：TOU 时段表 + 阶梯表 + 需量参数完整序列化。
 * 查询语义：账期日 D 先按活表定生效方案（站点方案优先，回落 site 0 默认），
 * 再取该方案的不可变快照。
 * 计算链经 {@link TariffSnapshotProvider} 消费本服务（快照优先），
 * 无快照场景（实时）才回退活表。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TariffSnapshotService implements TariffSnapshotProvider {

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
     * 账单生成时的快照入口：先按活表定「账期日生效方案」，再取该方案的快照，
     * 没有则现场补建。幂等：同方案只建一次。
     *
     * <p>为什么先定方案：若直接按 effective_date &le; 账期日找快照，旧方案快照
     * 总能命中，之后新建的方案永远不会被快照、改价不生效。方案一旦有快照即禁止
     * 改价/删除（TariffSchemeService），故「生效方案 → 其快照」是确定的。</p>
     *
     * @param siteId 站点
     * @param onDate 账期日
     * @return 账期日适用快照
     */
    @Transactional
    public TariffVersionSnapshot resolveSnapshot(Long siteId, LocalDate onDate) {
        TariffScheme scheme = findEffectiveIncludingDefault(siteId, onDate);
        if (scheme == null) {
            throw new BusinessException(404, "站点账期日无生效费率方案: site=" + siteId + " date=" + onDate);
        }
        TariffVersionSnapshot exist = findSchemeSnapshot(siteId, scheme.getId());
        return exist != null ? exist : snapshotScheme(siteId, scheme);
    }

    /**
     * 方案是否已被任一站点快照（即已参与计费）。
     *
     * @param schemeId 方案ID
     * @return 已快照返回 true
     */
    @Override
    public boolean isSnapshotted(Long schemeId) {
        return snapshotMapper.selectCount(new LambdaQueryWrapper<TariffVersionSnapshot>()
                .eq(TariffVersionSnapshot::getSchemeId, schemeId)) > 0;
    }

    /** 站点下某方案的最新快照；无则 null */
    private TariffVersionSnapshot findSchemeSnapshot(Long siteId, Long schemeId) {
        return snapshotMapper.selectOne(
                new LambdaQueryWrapper<TariffVersionSnapshot>()
                        .eq(TariffVersionSnapshot::getSiteId, siteId)
                        .eq(TariffVersionSnapshot::getSchemeId, schemeId)
                        .orderByDesc(TariffVersionSnapshot::getVersionNo)
                        .last("LIMIT 1"));
    }

    /** 建方案快照（幂等：同方案已有快照直接返回） */
    private TariffVersionSnapshot snapshotScheme(Long siteId, TariffScheme scheme) {
        if (scheme == null) {
            throw new BusinessException(404, "站点无生效费率方案: " + siteId);
        }
        TariffVersionSnapshot exist = findSchemeSnapshot(siteId, scheme.getId());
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
        try {
            snapshotMapper.insert(snap);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 首建并发（00:30 定时 job 与手动补算不同 jobId 可同时到达）：双算 versionNo
            // 撞 UNIQUE(site_id,version_no)——重读既有快照幂等返回，而非让整个日账单
            // job 标 failed（无脏数据但徒增失败噪音）
            log.info("tariff snapshot concurrent create, reusing existing: siteId={} schemeId={}",
                    siteId, scheme.getId());
            TariffVersionSnapshot winner = findSchemeSnapshot(siteId, scheme.getId());
            if (winner != null) {
                return winner;
            }
            throw e;
        }
        return snap;
    }

    /**
     * 计算链消费入口（TariffSnapshotProvider）：与 resolveSnapshot 同口径（生效方案 → 其快照），
     * 只读不建快照；无快照返回 null，调用方回退活表（未快照方案的活表即其当前内容）。
     */
    @Override
    public TariffSnapshotView findForDate(Long siteId, LocalDate onDate) {
        TariffScheme scheme = findEffectiveIncludingDefault(siteId, onDate);
        if (scheme == null) {
            return null;
        }
        TariffVersionSnapshot snap = findSchemeSnapshot(siteId, scheme.getId());
        return snap == null ? null : parseSnapshot(snap.getSnapshotJson());
    }

    /** 快照 JSON → 费率视图（与 serialize 字段一一对应） */
    private TariffSnapshotView parseSnapshot(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            String mode = root.path("mode").asText("tou");
            List<TariffPeriod> periods = new ArrayList<>();
            for (JsonNode n : root.path("tou")) {
                periods.add(new TariffPeriod(n.path("type").asText(),
                        LocalTime.parse(n.path("start").asText()),
                        LocalTime.parse(n.path("end").asText()),
                        new BigDecimal(n.path("price").asText("0"))));
            }
            List<StepPrice> steps = new ArrayList<>();
            for (JsonNode n : root.path("steps")) {
                JsonNode upper = n.path("upperKwh");
                steps.add(new StepPrice(
                        upper.isMissingNode() || upper.isNull() ? null : upper.asDouble(),
                        new BigDecimal(n.path("price").asText("0"))));
            }
            JsonNode demand = root.path("demand");
            BigDecimal demandPrice = demand.isMissingNode() || demand.path("pricePerKw").isMissingNode()
                    ? null : new BigDecimal(demand.path("pricePerKw").asText());
            return new TariffSnapshotView(mode, periods, steps, demandPrice);
        } catch (Exception e) {
            throw new BusinessException(500, "费率快照解析失败: " + e.getMessage());
        }
    }

    /** 站点专属方案优先，无则回退 siteId=0 默认方案（与 TariffQueryService 同口径） */
    /**
     * 复审 G-3：effective_date 为 NULL 视为「长期有效」（恒生效），排序 NULLS LAST——
     * 与 {@link com.energy.tariff.service.TariffQueryService#findEffectiveScheme} 同口径，
     * 快照链与实时链对 NULL 生效日的取舍一致。
     */
    private TariffScheme findEffectiveIncludingDefault(Long siteId, LocalDate onDate) {
        TariffScheme own = schemeMapper.selectList(
                        new LambdaQueryWrapper<TariffScheme>()
                                .eq(TariffScheme::getSiteId, siteId)
                                .and(w -> w.isNull(TariffScheme::getEffectiveDate)
                                        .or().le(TariffScheme::getEffectiveDate, onDate))
                                .last("ORDER BY effective_date DESC NULLS LAST LIMIT 1"))
                .stream().findFirst().orElse(null);
        if (own != null) {
            return own;
        }
        return schemeMapper.selectList(
                        new LambdaQueryWrapper<TariffScheme>()
                                .eq(TariffScheme::getSiteId, 0L)
                                .and(w -> w.isNull(TariffScheme::getEffectiveDate)
                                        .or().le(TariffScheme::getEffectiveDate, onDate))
                                .last("ORDER BY effective_date DESC NULLS LAST LIMIT 1"))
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

            // 与活表消费口径对齐（TelemetryTariffComputeServiceImpl.queryDemandPrice）：只取 max 型
            List<TariffDemand> demands = demandMapper.selectList(
                    new LambdaQueryWrapper<TariffDemand>()
                            .eq(TariffDemand::getSchemeId, schemeId)
                            .eq(TariffDemand::getDemandType, "max"));
            if (!demands.isEmpty()) {
                TariffDemand d = demands.get(0);
                ObjectNode dn = root.putObject("demand");
                dn.put("pricePerKw", d.getPricePerKw());
                dn.put("demandType", d.getDemandType());
            }
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new BusinessException(500, "费率快照序列化失败: " + e.getMessage());
        }
    }
}
