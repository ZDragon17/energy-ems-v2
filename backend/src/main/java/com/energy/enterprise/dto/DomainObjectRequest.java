package com.energy.enterprise.dto;

import lombok.Data;

import java.time.LocalDate;
import java.util.Map;

/**
 * 领域对象创建/更新请求。
 */
@Data
public class DomainObjectRequest {

    private Long siteId;

    private String domain;

    private String objectType;

    private String code;

    private String name;

    /** 结构化属性；服务端序列化为 jsonb，禁止脚本/表达式注入 */
    private Map<String, Object> attributes;

    private String status;

    private LocalDate effectiveFrom;

    private LocalDate effectiveTo;
}
