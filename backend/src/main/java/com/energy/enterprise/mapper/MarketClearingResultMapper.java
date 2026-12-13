package com.energy.enterprise.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.enterprise.entity.MarketClearingResult;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 市场清算结果 Mapper。 */
public interface MarketClearingResultMapper extends BaseMapper<MarketClearingResult> {

    @Select("SELECT * FROM market_clearing_result WHERE tenant_id = #{tenantId} "
            + "AND site_id = #{siteId} AND period = #{period} "
            + "AND market = #{market} AND product = #{product} FOR UPDATE")
    MarketClearingResult lockByIdentity(@Param("tenantId") Long tenantId,
                                        @Param("siteId") Long siteId,
                                        @Param("period") String period,
                                        @Param("market") String market,
                                        @Param("product") String product);
}
