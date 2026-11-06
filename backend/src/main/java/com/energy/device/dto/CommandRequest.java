package com.energy.device.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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

    /** 回执超时毫秒：设备 ACK 等待窗口，1000..300000；缺省 30000（与旧客户端一致，服务端默认可配） */
    @Min(value = 1000, message = "timeoutMs 不能小于 1000")
    @Max(value = 300000, message = "timeoutMs 不能大于 300000")
    private Integer timeoutMs;
}
