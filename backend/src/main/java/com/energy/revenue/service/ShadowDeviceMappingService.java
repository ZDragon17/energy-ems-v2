package com.energy.revenue.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.revenue.dto.ShadowDeviceMappingRequest;
import com.energy.revenue.entity.ShadowDeviceMapping;
import com.energy.revenue.mapper.ShadowDeviceMappingMapper;
import com.energy.site.entity.Site;
import com.energy.site.mapper.SiteMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 影子结算外部设备映射服务。
 *
 * <p>映射是平台设备与外部计量/结算系统之间对账的设备维度主数据：
 * 创建/更新时强校验设备归属（租户 + 站点），active 映射在外部编号维度唯一
 * （DB 部分唯一索引兜底并发），停用保留历史、允许同编号重建映射。</p>
 */
@Service
@RequiredArgsConstructor
public class ShadowDeviceMappingService {

    /** 允许的数据口径 */
    private static final Set<String> DATA_SCOPES = Set.of("energy", "demand", "revenue", "ocpp");
    /** 外部系统标识：字母数字与 . - _ */
    private static final Pattern SOURCE_SYSTEM_PATTERN = Pattern.compile("[A-Za-z0-9_.\\-]{1,64}");
    /** 外部设备编号：字母数字与 . - _ : / */
    private static final Pattern EXTERNAL_ID_PATTERN = Pattern.compile("[A-Za-z0-9_.\\-:/]{1,128}");

    private final ShadowDeviceMappingMapper mappingMapper;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final SiteMapper siteMapper;

    /**
     * 创建映射。
     *
     * @param req 请求
     * @return 落库后的映射
     */
    public ShadowDeviceMapping create(ShadowDeviceMappingRequest req) {
        validateRequest(req);
        ShadowDeviceMapping entity = new ShadowDeviceMapping();
        applyRequest(entity, req);
        entity.setTenantId(currentTenantId());
        entity.setStatus("active");
        try {
            mappingMapper.insert(entity);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "同一外部系统下该设备编号已存在生效映射（口径 "
                    + req.getDataScope() + "）");
        }
        return entity;
    }

    /**
     * 分页查询映射（站点维度走可见站点集合）。
     *
     * @param siteId       站点ID（可空）
     * @param sourceSystem 外部系统标识（可空，精确匹配）
     * @param dataScope    数据口径（可空，精确匹配）
     * @param page         页码
     * @param size         每页大小
     * @return 分页
     */
    public Page<ShadowDeviceMapping> page(Long siteId, String sourceSystem, String dataScope,
                                          long page, long size) {
        TenantContext.assertSiteVisible(siteId);
        LambdaQueryWrapper<ShadowDeviceMapping> q = new LambdaQueryWrapper<>();
        if (siteId != null) {
            q.eq(ShadowDeviceMapping::getSiteId, siteId);
        } else {
            Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                q.in(ShadowDeviceMapping::getSiteId, visible.isEmpty() ? Set.of(-1L) : visible);
            }
        }
        if (sourceSystem != null && !sourceSystem.isBlank()) {
            q.eq(ShadowDeviceMapping::getSourceSystem, sourceSystem);
        }
        if (dataScope != null && !dataScope.isBlank()) {
            q.eq(ShadowDeviceMapping::getDataScope, dataScope);
        }
        q.orderByDesc(ShadowDeviceMapping::getId);
        return mappingMapper.selectPage(new Page<>(page, size), q);
    }

    /**
     * 更新映射（停用态不可改；改外部编号时查重）。
     *
     * @param id  映射ID
     * @param req 请求
     * @return 更新后的映射
     */
    public ShadowDeviceMapping update(Long id, ShadowDeviceMappingRequest req) {
        validateRequest(req);
        ShadowDeviceMapping exist = requireActiveMapping(id);
        TenantContext.requireSiteVisible(exist.getSiteId());
        applyRequest(exist, req);
        try {
            mappingMapper.updateById(exist);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "同一外部系统下该设备编号已存在生效映射（口径 "
                    + req.getDataScope() + "）");
        }
        return exist;
    }

    /**
     * 停用映射（保留历史；同编号可另建新映射）。
     *
     * @param id 映射ID
     * @return 停用后的映射
     */
    public ShadowDeviceMapping retire(Long id) {
        ShadowDeviceMapping exist = requireActiveMapping(id);
        TenantContext.requireSiteVisible(exist.getSiteId());
        exist.setStatus("retired");
        exist.setUpdateTime(LocalDateTime.now());
        mappingMapper.updateById(exist);
        return exist;
    }

    /**
     * 按外部编号解析生效映射（对账归集入口）。
     *
     * @param sourceSystem     外部系统标识
     * @param externalDeviceId 外部设备编号
     * @param dataScope        数据口径
     * @return 生效映射；无则 404
     */
    public ShadowDeviceMapping resolve(String sourceSystem, String externalDeviceId, String dataScope) {
        if (sourceSystem == null || sourceSystem.isBlank()
                || externalDeviceId == null || externalDeviceId.isBlank()
                || dataScope == null || dataScope.isBlank()) {
            throw new BusinessException("sourceSystem/externalDeviceId/dataScope 不能为空");
        }
        ShadowDeviceMapping mapping = mappingMapper.selectOne(
                new LambdaQueryWrapper<ShadowDeviceMapping>()
                        .eq(ShadowDeviceMapping::getSourceSystem, sourceSystem)
                        .eq(ShadowDeviceMapping::getExternalDeviceId, externalDeviceId)
                        .eq(ShadowDeviceMapping::getDataScope, dataScope)
                        .eq(ShadowDeviceMapping::getStatus, "active"));
        if (mapping == null) {
            throw new BusinessException(404, "未找到生效映射: " + sourceSystem + "/" + externalDeviceId);
        }
        TenantContext.requireSiteVisible(mapping.getSiteId());
        return mapping;
    }

    private ShadowDeviceMapping requireActiveMapping(Long id) {
        if (id == null) {
            throw new BusinessException("id 不能为空");
        }
        ShadowDeviceMapping mapping = mappingMapper.selectById(id);
        if (mapping == null) {
            throw new BusinessException(404, "映射不存在");
        }
        if (!"active".equals(mapping.getStatus())) {
            throw new BusinessException(409, "映射已停用，不可变更");
        }
        return mapping;
    }

    private void applyRequest(ShadowDeviceMapping entity, ShadowDeviceMappingRequest req) {
        Long tenantId = currentTenantId();
        // 站点必须存在且归属当前租户（行级过滤器之外显式复核，fail-closed）
        Site site = siteMapper.selectById(req.getSiteId());
        if (site == null || !Objects.equals(site.getTenantId(), tenantId)) {
            throw new BusinessException(404, "站点不存在");
        }
        // 设备必须存在、未删除且归属当前租户（@TableLogic + 行级过滤器兜底）
        DeviceInstance device = deviceInstanceMapper.selectById(req.getDeviceId());
        if (device == null || !Objects.equals(device.getTenantId(), tenantId)) {
            throw new BusinessException(404, "设备不存在");
        }
        if (!Objects.equals(device.getSiteId(), req.getSiteId())) {
            throw new BusinessException(400, "设备 " + req.getDeviceId() + " 不归属站点 " + req.getSiteId());
        }
        TenantContext.requireSiteVisible(req.getSiteId());
        entity.setSiteId(req.getSiteId());
        entity.setDeviceId(req.getDeviceId());
        entity.setSourceSystem(req.getSourceSystem());
        entity.setExternalDeviceId(req.getExternalDeviceId());
        entity.setExternalSerial(req.getExternalSerial());
        entity.setDataScope(req.getDataScope());
        entity.setEffectiveFrom(req.getEffectiveFrom());
        entity.setEffectiveTo(req.getEffectiveTo());
        entity.setNote(req.getNote());
        entity.setUpdateTime(LocalDateTime.now());
    }

    private void validateRequest(ShadowDeviceMappingRequest req) {
        if (req == null || req.getSiteId() == null || req.getDeviceId() == null) {
            throw new BusinessException("siteId/deviceId 不能为空");
        }
        if (req.getSourceSystem() == null || !SOURCE_SYSTEM_PATTERN.matcher(req.getSourceSystem()).matches()) {
            throw new BusinessException("sourceSystem 非法（1-64 位字母数字与 .-_）");
        }
        if (req.getExternalDeviceId() == null || !EXTERNAL_ID_PATTERN.matcher(req.getExternalDeviceId()).matches()) {
            throw new BusinessException("externalDeviceId 非法（1-128 位字母数字与 .-_:/）");
        }
        if (req.getDataScope() == null || !DATA_SCOPES.contains(req.getDataScope())) {
            throw new BusinessException("dataScope 必须是 energy/demand/revenue/ocpp");
        }
        if (req.getEffectiveFrom() != null && req.getEffectiveTo() != null
                && req.getEffectiveFrom().isAfter(req.getEffectiveTo())) {
            throw new BusinessException("effectiveFrom 不能晚于 effectiveTo");
        }
        if (req.getExternalSerial() != null && req.getExternalSerial().length() > 128) {
            throw new BusinessException("externalSerial 超长（≤128）");
        }
        if (req.getNote() != null && req.getNote().length() > 2000) {
            throw new BusinessException("note 超长（≤2000）");
        }
    }

    private static Long currentTenantId() {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new BusinessException(403, "缺少租户上下文");
        }
        return tenantId;
    }
}
