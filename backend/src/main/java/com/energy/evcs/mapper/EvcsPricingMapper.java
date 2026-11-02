package com.energy.evcs.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.evcs.entity.EvcsPricing;
import org.apache.ibatis.annotations.Mapper;

/**
 * 站点充电定价 Mapper。
 */
@Mapper
public interface EvcsPricingMapper extends BaseMapper<EvcsPricing> {
}
