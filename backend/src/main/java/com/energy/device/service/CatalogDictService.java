package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.device.entity.DeviceType;
import com.energy.device.entity.Manufacturer;
import com.energy.device.mapper.DeviceTypeMapper;
import com.energy.device.mapper.ManufacturerMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 产品目录上游维度服务：设备类型 + 厂商品牌字典（平台共享目录）。
 *
 * <p>读：登录即可（接入向导/产品目录/设备展示联动的选型面）；
 * 写：仅平台超管（controller 角色门，与产品/告警模板/电价模板先例同口径）。</p>
 *
 * <p>约束：被产品引用的类型/厂商不可删除（防悬空外键），只能停用——
 * 停用后不再出现在新建产品选项中，既有产品与解码管线不受影响
 * （category/manufacturer 冗余列按值工作，不 join 字典）。</p>
 */
@Service
@RequiredArgsConstructor
public class CatalogDictService {

    private final DeviceTypeMapper deviceTypeMapper;
    private final ManufacturerMapper manufacturerMapper;
    private final com.energy.device.mapper.ProductTemplateMapper productTemplateMapper;

    // ==================== 设备类型 ====================

    /** 全部设备类型（启用在前、按 sort/ id 排序；管理页需要含停用行时走 allTypes） */
    public List<DeviceType> listTypes(boolean includeDisabled) {
        LambdaQueryWrapper<DeviceType> qw = new LambdaQueryWrapper<>();
        if (!includeDisabled) {
            qw.eq(DeviceType::getEnabled, 1);
        }
        qw.orderByAsc(DeviceType::getSort).orderByAsc(DeviceType::getId);
        return deviceTypeMapper.selectList(qw);
    }

    public DeviceType createType(DeviceType t) {
        validateType(t);
        if (existsType(t.getCode(), null)) {
            throw new BusinessException(409, "类型编码已存在: " + t.getCode());
        }
        if (t.getSort() == null) {
            t.setSort(0);
        }
        if (t.getEnabled() == null) {
            t.setEnabled(1);
        }
        try {
            deviceTypeMapper.insert(t);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // 复审 CC-05：并发穿过查重由 V65 全量唯一索引兜底，败者 500→409
            throw new BusinessException(409, "类型编码已存在（并发提交）: " + t.getCode());
        }
        return t;
    }

    public DeviceType updateType(Long id, DeviceType t) {
        DeviceType db = mustType(id);
        validateType(t);
        if (existsType(t.getCode(), id)) {
            throw new BusinessException(409, "类型编码已存在: " + t.getCode());
        }
        db.setCode(t.getCode());
        db.setName(t.getName());
        db.setDescription(t.getDescription());
        db.setSort(t.getSort() == null ? db.getSort() : t.getSort());
        db.setEnabled(t.getEnabled() == null ? db.getEnabled() : t.getEnabled());
        deviceTypeMapper.updateById(db);
        return db;
    }

    public void deleteType(Long id) {
        mustType(id);
        Long used = productCountByType(id);
        if (used > 0) {
            throw new BusinessException(409, "该类型已被 " + used + " 个产品引用，不可删除（可停用）");
        }
        deviceTypeMapper.deleteById(id);
    }

    // ==================== 厂商品牌 ====================

    public List<Manufacturer> listManufacturers(boolean includeDisabled) {
        LambdaQueryWrapper<Manufacturer> qw = new LambdaQueryWrapper<>();
        if (!includeDisabled) {
            qw.eq(Manufacturer::getEnabled, 1);
        }
        qw.orderByAsc(Manufacturer::getName);
        return manufacturerMapper.selectList(qw);
    }

    public Manufacturer createManufacturer(Manufacturer m) {
        validateManufacturer(m);
        if (existsManufacturer(m.getName(), null)) {
            throw new BusinessException(409, "厂商已存在: " + m.getName());
        }
        if (m.getEnabled() == null) {
            m.setEnabled(1);
        }
        try {
            manufacturerMapper.insert(m);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException(409, "厂商已存在（并发提交）: " + m.getName());
        }
        return m;
    }

    public Manufacturer updateManufacturer(Long id, Manufacturer m) {
        Manufacturer db = mustManufacturer(id);
        validateManufacturer(m);
        if (existsManufacturer(m.getName(), id)) {
            throw new BusinessException(409, "厂商已存在: " + m.getName());
        }
        db.setName(m.getName());
        db.setContact(m.getContact());
        db.setWebsite(m.getWebsite());
        db.setRemark(m.getRemark());
        db.setEnabled(m.getEnabled() == null ? db.getEnabled() : m.getEnabled());
        manufacturerMapper.updateById(db);
        return db;
    }

    public void deleteManufacturer(Long id) {
        mustManufacturer(id);
        Long used = productCountByManufacturer(id);
        if (used > 0) {
            throw new BusinessException(409, "该厂商已被 " + used + " 个产品引用，不可删除（可停用）");
        }
        manufacturerMapper.deleteById(id);
    }

    // ==================== 内部 ====================

    private void validateType(DeviceType t) {
        if (t.getCode() == null || !t.getCode().matches("[a-z][a-z0-9_]{1,31}")) {
            throw new BusinessException(400, "类型编码须为小写字母开头的 2-32 位小写字母/数字/下划线");
        }
        if (t.getName() == null || t.getName().isBlank() || t.getName().length() > 64) {
            throw new BusinessException(400, "类型名称须为 1-64 字");
        }
    }

    private void validateManufacturer(Manufacturer m) {
        if (m.getName() == null || m.getName().isBlank() || m.getName().length() > 128) {
            throw new BusinessException(400, "厂商名称须为 1-128 字");
        }
    }

    private DeviceType mustType(Long id) {
        DeviceType t = deviceTypeMapper.selectById(id);
        if (t == null) {
            throw new BusinessException(404, "设备类型不存在: " + id);
        }
        return t;
    }

    private Manufacturer mustManufacturer(Long id) {
        Manufacturer m = manufacturerMapper.selectById(id);
        if (m == null) {
            throw new BusinessException(404, "厂商不存在: " + id);
        }
        return m;
    }

    private boolean existsType(String code, Long excludeId) {
        LambdaQueryWrapper<DeviceType> qw = new LambdaQueryWrapper<DeviceType>().eq(DeviceType::getCode, code);
        if (excludeId != null) {
            qw.ne(DeviceType::getId, excludeId);
        }
        return deviceTypeMapper.selectCount(qw) > 0;
    }

    private boolean existsManufacturer(String name, Long excludeId) {
        LambdaQueryWrapper<Manufacturer> qw = new LambdaQueryWrapper<Manufacturer>().eq(Manufacturer::getName, name);
        if (excludeId != null) {
            qw.ne(Manufacturer::getId, excludeId);
        }
        return manufacturerMapper.selectCount(qw) > 0;
    }

    private Long productCountByType(Long typeId) {
        return productTemplateMapper.selectCount(
                new LambdaQueryWrapper<com.energy.device.entity.ProductTemplate>()
                        .eq(com.energy.device.entity.ProductTemplate::getTypeId, typeId));
    }

    private Long productCountByManufacturer(Long manufacturerId) {
        return productTemplateMapper.selectCount(
                new LambdaQueryWrapper<com.energy.device.entity.ProductTemplate>()
                        .eq(com.energy.device.entity.ProductTemplate::getManufacturerId, manufacturerId));
    }
}
