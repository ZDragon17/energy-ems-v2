package com.energy.billing.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.billing.engine.BillingPeriod;
import org.apache.ibatis.annotations.Mapper;

/**
 * 账期 Mapper。
 */
@Mapper
public interface BillingPeriodMapper extends BaseMapper<BillingPeriod> {
}
