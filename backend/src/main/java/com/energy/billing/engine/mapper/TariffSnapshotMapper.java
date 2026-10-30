package com.energy.billing.engine.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.billing.engine.TariffVersionSnapshot;
import org.apache.ibatis.annotations.Mapper;

/**
 * 费率快照 Mapper。
 */
@Mapper
public interface TariffSnapshotMapper extends BaseMapper<TariffVersionSnapshot> {
}
