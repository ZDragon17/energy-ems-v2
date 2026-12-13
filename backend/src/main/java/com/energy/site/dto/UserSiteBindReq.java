package com.energy.site.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 用户-站点绑定请求（全量覆盖）。
 */
@Data
public class UserSiteBindReq implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 站点ID列表 */
    @NotNull(message = "站点列表不能为空")
    @Size(max = 1000, message = "站点列表一次最多 1000 条（复审 SEC-03）")
    private List<Long> siteIds;
}
