package com.energy.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.device.dto.ProductTemplateRequest;
import com.energy.device.entity.ProductTemplate;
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
     * @param req 请求
     * @return 新实体
     */
    public ProductTemplate create(ProductTemplateRequest req) {
        ProductTemplate entity = new ProductTemplate();
        BeanUtils.copyProperties(req, entity);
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
        productTemplateMapper.updateById(entity);
        return entity;
    }

    /**
     * 逻辑删除。
     *
     * @param id 主键
     */
    public void delete(Long id) {
        productTemplateMapper.deleteById(id);
    }
}
