package com.energy.enterprise.dto;

import lombok.Data;

/**
 * 规则评估结果。
 */
@Data
public class RuleEvaluationResult {

    private Long ruleId;

    private String code;

    private String name;

    private String severity;

    private boolean matched;

    private String reason;
}
