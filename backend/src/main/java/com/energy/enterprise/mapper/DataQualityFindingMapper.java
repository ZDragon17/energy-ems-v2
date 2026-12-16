package com.energy.enterprise.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.enterprise.entity.DataQualityFinding;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

/** 数据质量发现项 Mapper。 */
public interface DataQualityFindingMapper extends BaseMapper<DataQualityFinding> {

    @Select("SELECT * FROM data_quality_finding WHERE id = #{id} AND tenant_id = #{tenantId} FOR UPDATE")
    DataQualityFinding lockById(@Param("id") Long id, @Param("tenantId") Long tenantId);

    @Select("SELECT * FROM data_quality_finding WHERE tenant_id = #{tenantId} "
            + "AND site_id = #{siteId} AND metric = #{metric} AND kind = #{kind} "
            + "AND window_start = #{windowStart} AND window_end = #{windowEnd} FOR UPDATE")
    DataQualityFinding lockByIdentity(@Param("tenantId") Long tenantId,
                                      @Param("siteId") Long siteId,
                                      @Param("metric") String metric,
                                      @Param("kind") String kind,
                                      @Param("windowStart") LocalDateTime windowStart,
                                      @Param("windowEnd") LocalDateTime windowEnd);
}
