package com.energy.vpp.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDate;

/**
 * 签约解约请求（G2-C 契约）。
 *
 * <p>生效日期自该日 00:00 起无效，最后有效日为其前一天；暂不支持未来预约解约。</p>
 */
@Data
public class TerminateRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 解约生效日 yyyy-MM-dd：须在起约之后且不晚于今天 */
    @NotNull(message = "effectiveDate 不能为空")
    private LocalDate effectiveDate;

    /** 解约原因 1..255 字符 */
    @NotBlank(message = "reason 不能为空")
    @Size(max = 255, message = "reason 不能超过 255 字符")
    private String reason;
}
