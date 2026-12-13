package com.energy.ocpp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.ocpp.entity.OcppChargePoint;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

/**
 * 充电桩状态 Mapper（V91: ocpp_charge_point）。
 * 自定义 SQL 位于 resources/mapper/ocpp/OcppChargePointMapper.xml。
 */
public interface OcppChargePointMapper extends BaseMapper<OcppChargePoint> {

    /**
     * 管理端绑定（预注册）：同租户同 cpId 已存在时更新绑定的设备/站点。
     *
     * @return 影响行数
     */
    int upsertBinding(@Param("tenantId") Long tenantId, @Param("siteId") Long siteId,
                      @Param("deviceId") Long deviceId, @Param("chargePointId") String chargePointId);

    /**
     * BootNotification 状态落库：重复 Boot 只刷新厂商/型号/固件/最后启动时间。
     *
     * @return 影响行数
     */
    int upsertBoot(@Param("tenantId") Long tenantId, @Param("siteId") Long siteId,
                   @Param("deviceId") Long deviceId, @Param("chargePointId") String chargePointId,
                   @Param("vendor") String vendor, @Param("model") String model,
                   @Param("serialNumber") String serialNumber, @Param("firmwareVersion") String firmwareVersion,
                   @Param("lastBootAt") LocalDateTime lastBootAt);

    /** 心跳刷新（租户条件由行级过滤器自动追加）。 */
    int refreshHeartbeat(@Param("chargePointId") String chargePointId,
                         @Param("heartbeatAt") LocalDateTime heartbeatAt);

    /** FirmwareStatusNotification 带版本号时刷新。 */
    int updateFirmwareVersion(@Param("chargePointId") String chargePointId,
                              @Param("firmwareVersion") String firmwareVersion);
}
