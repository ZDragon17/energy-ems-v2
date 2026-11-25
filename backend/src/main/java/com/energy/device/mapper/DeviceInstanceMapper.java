package com.energy.device.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.device.entity.DeviceInstance;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

/**
 * 设备实例 Mapper。自定义 SQL 位于 resources/mapper/device/DeviceInstanceMapper.xml。
 */
public interface DeviceInstanceMapper extends BaseMapper<DeviceInstance> {

    /** 历史读鉴权专用：含逻辑删除，仍经过租户行级过滤；查不到返回 null。 */
    Long selectSiteIdIncludingDeleted(@Param("id") Long id);

    /**
     * 上报时刷新设备心跳与在线状态。
     *
     * @param sn      设备序列号
     * @param heartbeat 心跳时间
     * @return 影响行数
     */
    int refreshHeartbeat(@Param("sn") String sn, @Param("heartbeat") LocalDateTime heartbeat);
}
