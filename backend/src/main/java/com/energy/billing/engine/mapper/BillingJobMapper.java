package com.energy.billing.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.billing.engine.BillingJobRecord;
import org.apache.ibatis.annotations.Mapper;

/**
 * 计费任务 Mapper。
 */
@Mapper
public interface BillingJobMapper extends BaseMapper<BillingJobRecord> {
}
