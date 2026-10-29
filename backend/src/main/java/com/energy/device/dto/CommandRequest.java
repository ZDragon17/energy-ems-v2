package com.energy.device.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 远程下发命令请求。
 */
@Data
public class CommandRequest {

    /** 功能码 */
    @NotBlank(message = "functionCode 不能为空")
    private String functionCode;

    /** 参数 JSON 字符串 */
    private String params;
}
