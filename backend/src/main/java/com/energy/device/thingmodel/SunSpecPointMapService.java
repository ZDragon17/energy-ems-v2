package com.energy.device.thingmodel;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.common.support.ClusterSignals;
import com.energy.device.thingmodel.mapper.SunSpecPointMapMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * SunSpec 点位映射管理（全量替换）。
 *
 * <p>模型定义与 sunssf 来自官方 JSON，本服务只维护"产品 → metric + 量纲倍率"，
 * 空映射表示回落 {@code SunSpecCodec} 内置默认映射。</p>
 */
@Service
@RequiredArgsConstructor
public class SunSpecPointMapService {

    private static final int MAX_MAPPINGS = 200;
    private static final Pattern METRIC_PATTERN = Pattern.compile("[A-Za-z0-9_.]+");

    private final SunSpecPointMapMapper mapper;
    private final ClusterSignals clusterSignals;

    @Transactional
    public void saveSunSpecMap(Long productId, List<SunSpecPointMap> mappings) {
        List<SunSpecPointMap> rows = mappings == null ? List.of() : mappings;
        if (rows.size() > MAX_MAPPINGS) {
            throw new BusinessException("SunSpec 点位映射超过 " + MAX_MAPPINGS + " 条上限");
        }
        Set<String> seen = new HashSet<>();
        for (SunSpecPointMap m : rows) {
            if (m.getModelId() == null || m.getModelId() <= 0) {
                throw new BusinessException("SunSpec 模型 ID 必须为正整数: " + m.getPointName());
            }
            if (m.getPointName() == null || m.getPointName().isBlank()) {
                throw new BusinessException("SunSpec 点位名不能为空");
            }
            if (m.getMetric() == null || !METRIC_PATTERN.matcher(m.getMetric()).matches()) {
                throw new BusinessException("SunSpec metric 非法: " + m.getMetric());
            }
            if (m.getUnitScale() == null) {
                m.setUnitScale(0);
            }
            if (m.getUnitScale() < -10 || m.getUnitScale() > 10) {
                throw new BusinessException("SunSpec 量纲倍率须为 -10..10: " + m.getMetric());
            }
            String key = m.getModelId() + "/" + m.getPointName();
            if (!seen.add(key)) {
                throw new BusinessException("SunSpec 模型点位重复映射: " + key);
            }
        }
        // V90：写入当前生效版本；此前存量行 version_no=1，行为不变。
        int version = mapper.currentVersion(productId);
        mapper.delete(new LambdaQueryWrapper<SunSpecPointMap>()
                .eq(SunSpecPointMap::getProductId, productId)
                .eq(SunSpecPointMap::getVersionNo, version));
        for (SunSpecPointMap m : rows) {
            m.setId(null);
            m.setTenantId(currentTenantId());
            m.setProductId(productId);
            m.setVersionNo(version);
            m.setCreateTime(LocalDateTime.now());
            mapper.insert(m);
        }
        clusterSignals.evictAfterCommit(ClusterSignals.Cache.SUNSPEC_POINT_MAP, productId.toString());
    }

    public List<SunSpecPointMap> sunSpecMapOf(Long productId) {
        return mapper.selectCurrent(productId);
    }

    /** 指定历史版本映射（版本回看）；管理端只读用。 */
    public List<SunSpecPointMap> sunSpecMapOf(Long productId, int versionNo) {
        return mapper.selectByVersion(productId, versionNo);
    }

    /** 派生产品时复制指定版本映射到新产品（version_no 重置为 1）。 */
    public void copyVersionToProduct(Long fromProductId, int fromVersionNo,
                                     Long toProductId, int toVersionNo) {
        for (SunSpecPointMap m : mapper.selectByVersion(fromProductId, fromVersionNo)) {
            SunSpecPointMap copy = new SunSpecPointMap();
            copy.setTenantId(currentTenantId());
            copy.setProductId(toProductId);
            copy.setVersionNo(toVersionNo);
            copy.setModelId(m.getModelId());
            copy.setPointName(m.getPointName());
            copy.setMetric(m.getMetric());
            copy.setUnitScale(m.getUnitScale());
            copy.setCreateTime(LocalDateTime.now());
            mapper.insert(copy);
        }
    }

    /**
     * 发布新物模型版本时，把当前生效映射复制为新版本快照。
     * 与 publish 同事务，保证"模型版本 ↔ 映射版本"同口径。
     */
    public void snapshotToVersion(Long productId, int newVersionNo) {
        for (SunSpecPointMap m : mapper.selectCurrent(productId)) {
            SunSpecPointMap copy = new SunSpecPointMap();
            copy.setTenantId(m.getTenantId());
            copy.setProductId(productId);
            copy.setVersionNo(newVersionNo);
            copy.setModelId(m.getModelId());
            copy.setPointName(m.getPointName());
            copy.setMetric(m.getMetric());
            copy.setUnitScale(m.getUnitScale());
            copy.setCreateTime(LocalDateTime.now());
            mapper.insert(copy);
        }
    }

    /** 上下文缺失时回退 1（平台共享目录，兼容无登录态的内部调用） */
    private static Long currentTenantId() {
        Long tenantId = TenantContext.getTenantId();
        return tenantId == null ? 1L : tenantId;
    }
}
