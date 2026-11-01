package com.energy.device.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 数据上报请求。
 */
@Data
public class TelemetryReportRequest {

    /** 设备序列号 */
    @NotBlank(message = "sn 不能为空")
    @Size(max = 64, message = "sn 长度不能超过 64")
    private String sn;

    /** 指标名（白名单字符 + 长度约束：恶意超长/怪名 metric 会撑大下游缓存与索引） */
    @NotBlank(message = "metric 不能为空")
    @Size(max = 64, message = "metric 长度不能超过 64")
    @Pattern(regexp = "[A-Za-z0-9_.]+", message = "metric 仅允许字母数字下划线点")
    private String metric;

    /** 指标值 */
    @NotNull(message = "value 不能为空")
    private BigDecimal value;

    /** 采集时间戳（可选，默认当前时间） */
    private String ts;
}
