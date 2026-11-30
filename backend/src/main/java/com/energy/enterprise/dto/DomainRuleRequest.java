package com.energy.enterprise.dto;

import lombok.Data;

import java.util.Map;

/**
 * 领域规则创建请求。
 */
@Data
public class DomainRuleRequest {

    private Long siteId;

    private String domain;

    private String ruleType;

    private String code;

    private String name;

    /** 声明式规则表达式（all/any/not + 字段/关系条件），不接受脚本 */
    private Map<String, Object> expression;

    private String severity;

    private Boolean enabled;
}
