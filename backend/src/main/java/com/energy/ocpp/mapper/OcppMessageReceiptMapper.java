package com.energy.ocpp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.ocpp.entity.OcppMessageReceipt;
import org.apache.ibatis.annotations.Param;

/**
 * 入站 CALL 幂等回执 Mapper（V91: ocpp_message_receipt）。
 * 自定义 SQL 位于 resources/mapper/ocpp/OcppMessageReceiptMapper.xml。
 */
public interface OcppMessageReceiptMapper extends BaseMapper<OcppMessageReceipt> {

    /** 查缓存响应 payload（NULL 表示尚未处理完或不存在）。 */
    String findResponseJson(@Param("tenantId") Long tenantId,
                            @Param("chargePointId") String chargePointId,
                            @Param("messageId") String messageId);

    /**
     * 幂等占位：同键只插入一次。
     *
     * @return 1=本调用抢到处理权；0=已有并发/重放
     */
    int reserve(@Param("tenantId") Long tenantId, @Param("chargePointId") String chargePointId,
                @Param("messageId") String messageId, @Param("action") String action);

    /** 回填响应 payload；只写一次，防后来者覆盖重放结果。 */
    int complete(@Param("tenantId") Long tenantId, @Param("chargePointId") String chargePointId,
                 @Param("messageId") String messageId, @Param("responseJson") String responseJson);

    /** 复审 M-01：释放未完成占位（只删 response_json IS NULL 的 PENDING 行）。 */
    int deleteReservation(@Param("tenantId") Long tenantId, @Param("chargePointId") String chargePointId,
                          @Param("messageId") String messageId);

    /** 清理过期回执（调度线程调用，无 TenantContext 时行级过滤器旁路=全租户清理）。 */
    int purgeExpired(@Param("days") int days);
}
