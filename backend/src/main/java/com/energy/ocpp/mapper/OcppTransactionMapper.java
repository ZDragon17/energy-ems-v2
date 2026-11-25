package com.energy.ocpp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.ocpp.entity.OcppTransaction;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * OCPP 事务 Mapper（V91 + V92: ocpp_transaction）。
 * 自定义 SQL 位于 resources/mapper/ocpp/OcppTransactionMapper.xml。
 */
public interface OcppTransactionMapper extends BaseMapper<OcppTransaction> {

    /**
     * Started：建事务行；重复 Started 不覆盖已有起始时间。
     *
     * @return 影响行数
     */
    int upsertStarted(@Param("tenantId") Long tenantId, @Param("siteId") Long siteId,
                      @Param("deviceId") Long deviceId, @Param("chargePointId") String chargePointId,
                      @Param("connectorId") Integer connectorId, @Param("transactionId") String transactionId,
                      @Param("idToken") String idToken, @Param("startedAt") LocalDateTime startedAt,
                      @Param("startKwh") BigDecimal startKwh);

    /** Updated：推进累计读数与状态。 */
    int updateUpdated(@Param("chargePointId") String chargePointId,
                      @Param("transactionId") String transactionId,
                      @Param("endKwh") BigDecimal endKwh,
                      @Param("energyKwh") BigDecimal energyKwh);

    /** Ended：本阶段只落事务终态；计费桥接留 T04。 */
    int updateEnded(@Param("chargePointId") String chargePointId,
                    @Param("transactionId") String transactionId,
                    @Param("endedAt") LocalDateTime endedAt,
                    @Param("endKwh") BigDecimal endKwh,
                    @Param("energyKwh") BigDecimal energyKwh,
                    @Param("stopReason") String stopReason);

    /**
     * 计费桥接专用：锁住事务行后读取（幂等标志 charge_session_id）。
     *
     * <p>租户条件由行级过滤器追加；调用方必须在事务中执行。</p>
     */
    OcppTransaction selectForUpdate(@Param("chargePointId") String chargePointId,
                                    @Param("transactionId") String transactionId);

    /** 回填桥接结果：CAS 保护，一行只允许回填一次。 */
    int markBridged(@Param("id") Long id, @Param("sessionId") Long sessionId);

    /** Ended 时取起始读数以计算本次电量（租户条件由行级过滤器追加）。 */
    BigDecimal selectStartKwh(@Param("chargePointId") String chargePointId,
                              @Param("transactionId") String transactionId);
}
