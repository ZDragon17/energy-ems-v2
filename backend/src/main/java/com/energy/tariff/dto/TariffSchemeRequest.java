package com.energy.tariff.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDate;

/**
 * 费率方案创建/更新请求。
 */
@Data
public class TariffSchemeRequest {

    /** 站点ID（站点方案必填；平台模板为空——模板端点忽略此字段） */
    private Long siteId;

    /** 方案名称 */
    @NotBlank(message = "name 不能为空")
    private String name;

    /** 计费模式：tou / stepped / demand */
    @NotBlank(message = "mode 不能为空")
    private String mode;

    /** 生效日期 */
    private LocalDate effectiveDate;
}
