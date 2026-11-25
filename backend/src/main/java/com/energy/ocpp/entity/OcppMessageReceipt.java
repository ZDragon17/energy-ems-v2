package com.energy.ocpp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 入站 CALL 幂等回执实体（表 ocpp_message_receipt，V91）。
 *
 * <p>只记入站 CALL；{@code responseJson} 存响应 payload（不是整帧），
 * 回放时由 {@code OcppMessage.callResult(id, cached)} 重建。</p>
 */
@Data
@TableName("ocpp_message_receipt")
public class OcppMessageReceipt {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 租户ID */
    private Long tenantId;

    /** 桩编号 */
    private String chargePointId;

    /** OCPP messageId */
    private String messageId;

    /** OCPP action */
    private String action;

    /** 缓存的响应 payload JSON；reserve 时为 NULL */
    private String responseJson;

    private LocalDateTime createTime;
}
