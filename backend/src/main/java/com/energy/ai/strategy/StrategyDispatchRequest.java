package com.energy.ai.strategy;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serializable;

/**
 * 策略下发请求（前端策略面板四模式）。
 */
@Data
public class StrategyDispatchRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    @NotNull(message = "deviceId 不能为空")
    private Long deviceId;

    @NotBlank(message = "mode 不能为空")
    private String mode;
}
