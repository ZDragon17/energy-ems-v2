package com.energy.ocpp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.ocpp.entity.OcppConnector;
import org.apache.ibatis.annotations.Param;

/**
 * 枪口状态 Mapper（V91: ocpp_connector）。
 * 自定义 SQL 位于 resources/mapper/ocpp/OcppConnectorMapper.xml。
 */
public interface OcppConnectorMapper extends BaseMapper<OcppConnector> {

    /**
     * StatusNotification 落库：按 (tenant, cp, connector) upsert。
     *
     * @return 影响行数
     */
    int upsertStatus(@Param("tenantId") Long tenantId, @Param("chargePointId") String chargePointId,
                     @Param("connectorId") Integer connectorId, @Param("status") String status,
                     @Param("errorCode") String errorCode,
                     @Param("currentTransactionId") String currentTransactionId);
}
