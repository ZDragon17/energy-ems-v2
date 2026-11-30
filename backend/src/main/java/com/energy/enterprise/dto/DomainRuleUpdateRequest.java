package com.energy.enterprise.dto;

import lombok.Data;

import java.util.Map;

/** 领域规则更新请求。 */
@Data
public class DomainRuleUpdateRequest {

    private String name;

    private Map<String, Object> expression;

    private String severity;

    private Boolean enabled;
}
