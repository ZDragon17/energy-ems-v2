package com.energy.iot.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.iot.auth.DeviceApiKey;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 设备 API-Key Mapper。
 */
@Mapper
public interface DeviceApiKeyMapper extends BaseMapper<DeviceApiKey> {
    @Select("""
            SELECT k.* FROM device_api_key k
            JOIN device_instance d ON d.id = k.device_id AND d.tenant_id = k.tenant_id
            WHERE k.key_hash = #{hash} AND k.status = 'active' AND d.sn = #{sn} AND d.deleted = 0
            """)
    DeviceApiKey findActiveForSn(@Param("hash") String hash, @Param("sn") String sn);
}
