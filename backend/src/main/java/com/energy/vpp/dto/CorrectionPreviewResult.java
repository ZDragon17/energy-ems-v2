package com.energy.vpp.dto;

import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 结算更正预览结果（G2-C 契约）：新旧补偿/差额/输入指纹/原版本/输入明细。
 *
 * <p>delta 仅为凭据差额，不代表已退款/已收款。</p>
 */
@Data
public class CorrectionPreviewResult implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 被修订的原结算ID */
    private Long originalId;

    /** 被修订的原版本号 */
    private Integer originalVersion;

    /** 原容量补偿 */
    private BigDecimal originalCapacityCompensation;

    /** 原电量补偿 */
    private BigDecimal originalEnergyCompensation;

    /** 原合计 */
    private BigDecimal originalTotal;

    /** 修订后容量补偿（更正只改调度输入，容量口径不变） */
    private BigDecimal newCapacityCompensation;

    /** 修订后电量补偿 */
    private BigDecimal newEnergyCompensation;

    /** 修订后合计 */
    private BigDecimal newTotal;

    /** 新旧差额（凭据，不是退款/收款） */
    private BigDecimal delta;

    /** 输入 SHA-256 指纹（提交时回传） */
    private String inputFingerprint;

    /** 修订后完整输入快照 JSON */
    private String inputSnapshot;

    /** 参与计算的调度输入明细（原单未冲销行 + 补录行） */
    private List<Map<String, Object>> dispatchInputs;

    /** 本次冲销的调度ID */
    private List<Long> voidedDispatchIds;

    /** 本次补录的调度输入 */
    private List<CorrectionDispatchInput> additions;
}
