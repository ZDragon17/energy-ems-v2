package com.energy.enterprise.dto;

import lombok.Data;

import java.util.Map;

/**
 * 领域事件登记请求。
 */
@Data
public class DomainEventRequest {

    private Long siteId;

    private String domain;

    private String eventType;

    private Long objectId;

    private String eventKey;

    private Map<String, Object> payload;
}
