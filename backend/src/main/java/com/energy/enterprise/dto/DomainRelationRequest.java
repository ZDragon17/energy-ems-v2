package com.energy.enterprise.dto;

import lombok.Data;

import java.time.LocalDate;
import java.util.Map;

/**
 * 领域关系创建请求。
 */
@Data
public class DomainRelationRequest {

    private String domain;

    private String relationType;

    private Long fromObjectId;

    private Long toObjectId;

    private Map<String, Object> attributes;

    private LocalDate validFrom;

    private LocalDate validTo;
}
