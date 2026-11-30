package com.energy.enterprise.dto;

import lombok.Data;

import java.time.LocalDate;
import java.util.Map;

/** 领域关系状态与有效期更新请求。 */
@Data
public class DomainRelationUpdateRequest {

    private String status;

    private Map<String, Object> attributes;

    private LocalDate validFrom;

    private LocalDate validTo;
}
