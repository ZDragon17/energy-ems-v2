package com.energy.device.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 数据上报请求。
 */
@Data
public class TelemetryReportRequest {

    /** 设备序列号 */
    @NotBlank(message = "sn 不能为空")
    private String sn;

    /** 指标名 */
    @NotBlank(message = "metric 不能为空")
    private String metric;

    /** 指标值 */
    @NotNull(message = "value 不能为空")
    private BigDecimal value;

    /** 采集时间戳（可选，默认当前时间） */
    private String ts;
}
