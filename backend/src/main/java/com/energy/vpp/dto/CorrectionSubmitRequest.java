package com.energy.vpp.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 结算更正提交请求（G2-C 契约）：预览 body + requestId/expectedVersion/inputFingerprint。
 *
 * <p>服务端在同一事务内按当前输入重校指纹后才替换 current；不接收客户端金额。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class CorrectionSubmitRequest extends CorrectionPreviewRequest {

    private static final long serialVersionUID = 1L;

    /** 客户端 UUID 幂等键：同内容重试返回同一修订，不同内容 409 */
    @NotBlank(message = "requestId 不能为空")
    private String requestId;

    /** 期望的原 current 版本号（乐观并发） */
    @NotNull(message = "expectedVersion 不能为空")
    private Integer expectedVersion;

    /** 预览返回的输入 SHA-256 指纹 */
    @NotBlank(message = "inputFingerprint 不能为空")
    private String inputFingerprint;
}
