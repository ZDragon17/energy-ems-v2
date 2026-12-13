package com.energy.enterprise.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.enterprise.entity.DomainEvent;
import org.apache.ibatis.annotations.Insert;

public interface DomainEventMapper extends BaseMapper<DomainEvent> {

    @Insert("INSERT INTO domain_event (tenant_id, site_id, domain, event_type, object_id, "
            + "event_key, payload, outcome, create_time) "
            + "VALUES (#{tenantId}, #{siteId}, #{domain}, #{eventType}, #{objectId}, "
            + "#{eventKey}, #{payload,typeHandler=com.energy.common.mybatis.JsonbTypeHandler}, "
            + "#{outcome}, #{createTime}) "
            + "ON CONFLICT (tenant_id, event_type, event_key) DO NOTHING")
    int insertIgnore(DomainEvent event);
}
