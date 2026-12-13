package com.energy.evcs.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 充电会话实体（charge_session）：一次充电的全生命周期。
 *
 * <p>建模参考 orise-charge-cloud 的充电订单（startChargeSeq 状态机 + 结算汇总），
 * 适配本平台的遥测驱动模式：会话由 chargingPower 遥测推断（&gt;0 开会话、回 0 结束），
 * 电量取 chargeKwh 当日累计差，费用取 evcs_pricing 当日生效单价。</p>
 */
@Data
@TableName("charge_session")
public class ChargeSession {

    /** 状态：充电中 */
    public static final String STATUS_CHARGING = "charging";
    /** 状态：已结束 */
    public static final String STATUS_FINISHED = "finished";

    /** 停止原因：正常结束（功率回 0） */
    public static final String STOP_NORMAL = "normal";
    /** 停止原因：设备离线超时（无 chargingPower 读数，按最后已知状态收口） */
    public static final String STOP_OFFLINE = "offline";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    private Long siteId;

    private Long deviceId;

    private String deviceSn;

    /** charging 充电中 / finished 已结束 */
    private String status;

    private LocalDateTime startTime;

    private LocalDateTime endTime;

    /** 开始时 chargeKwh 当日累计读数 */
    private BigDecimal startKwh;

    /** 结束时 chargeKwh 当日累计读数 */
    private BigDecimal endKwh;

    /** 会话电量（kWh） */
    private BigDecimal energyKwh;

    /** 充电电费（元） */
    private BigDecimal elecFee;

    /** 服务费（元） */
    private BigDecimal serviceFee;

    /** 总费用（元） */
    private BigDecimal totalFee;

    /** normal / offline / manual */
    private String stopReason;

    /** V94：来源 OCPP 事务主键（ocpp_transaction.id）；非空时与 tenant_id 组成唯一部分索引，DB 防双计费兜底。 */
    private Long ocppTransactionId;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
