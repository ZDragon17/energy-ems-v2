package com.energy.system.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.system.entity.SysTenant;
import org.apache.ibatis.annotations.Mapper;

/**
 * 租户主表 Mapper。
 */
@Mapper
public interface SysTenantMapper extends BaseMapper<SysTenant> {
}
