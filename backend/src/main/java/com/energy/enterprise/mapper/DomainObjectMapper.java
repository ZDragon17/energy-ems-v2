package com.energy.enterprise.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.enterprise.entity.DomainObject;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface DomainObjectMapper extends BaseMapper<DomainObject> {

    @Update("UPDATE domain_object SET version = version + 1, name = #{entity.name}, "
            + "attributes = #{entity.attributes,typeHandler=com.energy.common.mybatis.JsonbMapTypeHandler}, "
            + "status = #{entity.status}, "
            + "effective_from = #{entity.effectiveFrom}, effective_to = #{entity.effectiveTo}, "
            + "update_time = now() WHERE id = #{entity.id} AND tenant_id = #{tenantId} "
            + "AND version = #{expectedVersion}")
    int updateWithVersion(@Param("entity") DomainObject entity, @Param("tenantId") Long tenantId,
                          @Param("expectedVersion") Integer expectedVersion);
}
