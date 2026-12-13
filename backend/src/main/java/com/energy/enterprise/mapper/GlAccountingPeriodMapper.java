package com.energy.enterprise.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.enterprise.entity.GlAccountingPeriod;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 会计账期 Mapper。 */
public interface GlAccountingPeriodMapper extends BaseMapper<GlAccountingPeriod> {

    @Select("SELECT * FROM gl_accounting_period WHERE tenant_id = #{tenantId} "
            + "AND site_id = #{siteId} AND period = #{period} FOR UPDATE")
    GlAccountingPeriod lockPeriod(@Param("tenantId") Long tenantId,
                                  @Param("siteId") Long siteId,
                                  @Param("period") String period);
}
