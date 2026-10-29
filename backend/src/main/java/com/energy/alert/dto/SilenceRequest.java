package com.energy.alert.dto;

import lombok.Data;

/**
 * 告警静默请求。
 */
@Data
public class SilenceRequest {

    /** 规则ID */
    private Long ruleId;

    /** 静默时长（分钟） */
    private Integer minutes;
}
