package com.energy.device.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.device.entity.DeviceInstance;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 设备实例 Mapper。
 */
public interface DeviceInstanceMapper extends BaseMapper<DeviceInstance> {

    /** 历史读鉴权专用：含逻辑删除，仍经过租户行级过滤；查不到返回 null。 */
    @Select("SELECT site_id FROM device_instance WHERE id = #{id}")
    Long selectSiteIdIncludingDeleted(@Param("id") Long id);

    /**
     * 上报时刷新设备心跳与在线状态。
     *
     * @param sn      设备序列号
     * @param heartbeat 心跳时间
     * @return 影响行数
     */
    @Update("UPDATE device_instance SET last_heartbeat = #{heartbeat}, status = 'online', update_time = now() " +
            "WHERE sn = #{sn} AND deleted = 0")
    int refreshHeartbeat(@Param("sn") String sn, @Param("heartbeat") LocalDateTime heartbeat);
}
