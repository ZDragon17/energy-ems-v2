package com.energy.enterprise.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.enterprise.entity.IntegrationSyncJob;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 外部系统同步作业 Mapper。 */
public interface IntegrationSyncJobMapper extends BaseMapper<IntegrationSyncJob> {

    @Select("SELECT * FROM integration_sync_job WHERE id = #{id} FOR UPDATE")
    IntegrationSyncJob lockById(@Param("id") Long id);
}
