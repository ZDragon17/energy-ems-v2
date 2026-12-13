package com.energy.vpp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serializable;
import java.util.List;

/**
 * 结算更正预览请求（G2-C 契约）：additions / voidDispatchIds 至少一项非空。
 *
 * <p>预览只读计算，不写业务表；返回输入指纹与新旧差额。</p>
 */
@Data
public class CorrectionPreviewRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 更正原因 1..255 字符 */
    @NotBlank(message = "reason 不能为空")
    @Size(max = 255, message = "reason 不能超过 255 字符")
    private String reason;

    /** 补录调度输入（与目标结算同签约同月份） */
    @Valid
    private List<CorrectionDispatchInput> additions;

    /** 冲销的既有调度ID（原行保留，仅置 voided=true） */
    private List<Long> voidDispatchIds;
}
