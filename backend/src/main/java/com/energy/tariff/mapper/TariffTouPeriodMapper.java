package com.energy.tariff.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.tariff.entity.TariffTouPeriod;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 分时时段 Mapper。
 */
public interface TariffTouPeriodMapper extends BaseMapper<TariffTouPeriod> {

    /**
     * 方案行级锁（R164 并发重叠守卫）：SELECT FOR UPDATE 父方案行，
     * 同方案的全部时段写操作在事务内串行化——重叠校验（check-then-insert）
     * 在锁内执行才真正互斥。锁随事务提交/回滚自动释放。
     *
     * @param schemeId 方案ID
     * @return 行数（0=方案不存在，调用方前置校验已挡）
     */
    @Select("SELECT id FROM tariff_scheme WHERE id = #{schemeId} FOR UPDATE")
    int lockSchemeRow(@Param("schemeId") Long schemeId);
}
