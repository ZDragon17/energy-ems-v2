package com.energy.iot.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.iot.auth.DeviceApiKey;
import org.apache.ibatis.annotations.Mapper;

/**
 * 设备 API-Key Mapper。
 */
@Mapper
public interface DeviceApiKeyMapper extends BaseMapper<DeviceApiKey> {
}
