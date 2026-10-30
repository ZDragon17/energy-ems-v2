package com.energy.iot.shadow.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.iot.shadow.DeviceShadow;
import org.apache.ibatis.annotations.Mapper;

/**
 * 设备影子 Mapper。
 */
@Mapper
public interface DeviceShadowMapper extends BaseMapper<DeviceShadow> {
}
