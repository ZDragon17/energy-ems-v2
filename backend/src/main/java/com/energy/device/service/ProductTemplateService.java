package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.device.dto.ProductTemplateRequest;
import com.energy.device.entity.DeviceInstance;
import com.energy.device.entity.ProductTemplate;
import com.energy.device.mapper.DeviceInstanceMapper;
import com.energy.device.mapper.ProductTemplateMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 产品模板（物模型）业务服务。
 */
@Service
@RequiredArgsConstructor
public class ProductTemplateService {

    private final ProductTemplateMapper productTemplateMapper;
    private final DeviceInstanceMapper deviceInstanceMapper;
    private final com.energy.device.mapper.DeviceTypeMapper deviceTypeMapper;
    private final com.energy.device.mapper.ManufacturerMapper manufacturerMapper;

    /**
     * 按品类查询产品模板。
     *
     * @param category pcs/inverter/meter/charger
     * @return 列表
     */
    public List<ProductTemplate> listByCategory(String category) {
        return productTemplateMapper.selectList(
                new LambdaQueryWrapper<ProductTemplate>()
                        .eq(ProductTemplate::getCategory, category)
                        .orderByDesc(ProductTemplate::getId));
    }

    /**
     * 查询全部（管理后台用）。
     *
     * @return 列表
     */
    public List<ProductTemplate> list() {
        return productTemplateMapper.selectList(
                new LambdaQueryWrapper<ProductTemplate>().orderByDesc(ProductTemplate::getId));
    }

    /**
     * 按主键查询。
     *
     * @param id 主键
     * @return 实体
     */
    public ProductTemplate getById(Long id) {
        ProductTemplate entity = productTemplateMapper.selectById(id);
        if (entity == null) {
            throw new BusinessException(404, "产品模板不存在: " + id);
        }
        return entity;
    }

    /**
     * 新建产品模板。
     *
     * <p>产品模板是平台共享目录（协议/物模型编解码资产，同一设备型号跨客户复用）：
     * 一律落平台行（tenant_id=1，与告警/电价模板同口径）——不盖章会插 NULL 脏行；
     * 写入口已由模块门（write "admin"）+ 角色门双层限平台方。</p>
     *
     * <p>V65 维度化：typeId/manufacturerId 外键由 create/update 直接携带（前端
     * 从字典下拉选）；category/manufacturer 冗余列据此反解盖章——解码管线与
     * 看板/AI 查询按冗余列工作，不 join 字典。</p>
     *
     * @param req 请求
     * @return 新实体
     */
    public ProductTemplate create(ProductTemplateRequest req) {
        ProductTemplate entity = new ProductTemplate();
        BeanUtils.copyProperties(req, entity);
        stampDimension(entity, resolveTypeId(req), req.getManufacturerId());
        entity.setTenantId(1L);
        if (entity.getStatus() == null) {
            entity.setStatus(1);
        }
        productTemplateMapper.insert(entity);
        return entity;
    }

    /**
     * 更新产品模板。
     *
     * @param id  主键
     * @param req 请求
     * @return 实体
     */
    public ProductTemplate update(Long id, ProductTemplateRequest req) {
        ProductTemplate entity = getById(id);
        BeanUtils.copyProperties(req, entity);
        entity.setId(id);
        stampDimension(entity, resolveTypeId(req), req.getManufacturerId());
        productTemplateMapper.updateById(entity);
        return entity;
    }

    /**
     * 兼容旧调用：typeId 缺省时按 category code 反查类型行——
     * 既有脚本/测试只传 category 的 payload 继续工作。
     */
    private Long resolveTypeId(ProductTemplateRequest req) {
        if (req.getTypeId() != null) {
            return req.getTypeId();
        }
        com.energy.device.entity.DeviceType t = deviceTypeMapper.selectOne(
                new LambdaQueryWrapper<com.energy.device.entity.DeviceType>()
                        .eq(com.energy.device.entity.DeviceType::getCode, req.getCategory()));
        return t == null ? null : t.getId();
    }

    /**
     * 维度联动盖章：外键校验存在且启用，冗余列从字典反解——
     * 保证 product_template.category/manufacturer 与字典行始终一致。
     */
    private void stampDimension(ProductTemplate entity, Long typeId, Long manufacturerId) {
        if (typeId == null) {
            throw new BusinessException(400, "请选择设备类型");
        }
        com.energy.device.entity.DeviceType type = deviceTypeMapper.selectById(typeId);
        if (type == null || type.getEnabled() == null || type.getEnabled() != 1) {
            throw new BusinessException(400, "设备类型不存在或已停用: " + typeId);
        }
        entity.setTypeId(typeId);
        entity.setCategory(type.getCode());
        if (manufacturerId == null) {
            throw new BusinessException(400, "请选择厂商品牌");
        }
        com.energy.device.entity.Manufacturer mfr = manufacturerMapper.selectById(manufacturerId);
        if (mfr == null || mfr.getEnabled() == null || mfr.getEnabled() != 1) {
            throw new BusinessException(400, "厂商不存在或已停用: " + manufacturerId);
        }
        entity.setManufacturerId(manufacturerId);
        entity.setManufacturer(mfr.getName());
    }

    /**
     * 逻辑删除，删除前校验设备引用。
     *
     * <p>仍被设备实例引用的产品模板不可删除：产品被删后设备与产品断链，
     * 计费侧按 category=meter 反查产品 ID 的电表集合会遗漏这些设备，
     * 导致日账单电量静默按 0 计。所有品类统一阻断，行为一致。</p>
     *
     * @param id 主键
     */
    public void delete(Long id) {
        Long refCount = deviceInstanceMapper.selectCount(
                new LambdaQueryWrapper<DeviceInstance>().eq(DeviceInstance::getProductId, id));
        if (refCount != null && refCount > 0) {
            throw new BusinessException("该产品模板已有 " + refCount + " 台设备使用，不可删除");
        }
        productTemplateMapper.deleteById(id);
    }
}
