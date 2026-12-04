package com.energy.enterprise.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.enterprise.entity.DomainRule;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface DomainRuleMapper extends BaseMapper<DomainRule> {

    @Update("UPDATE domain_rule SET version = version + 1, name = #{entity.name}, "
            + "expression = #{entity.expression,typeHandler=com.energy.common.mybatis.JsonbMapTypeHandler}, "
            + "severity = #{entity.severity}, enabled = #{entity.enabled}, "
            + "update_time = now() WHERE id = #{entity.id} AND tenant_id = #{tenantId} "
            + "AND version = #{expectedVersion}")
    int updateWithVersion(@Param("entity") DomainRule entity, @Param("tenantId") Long tenantId,
                          @Param("expectedVersion") Integer expectedVersion);
}
