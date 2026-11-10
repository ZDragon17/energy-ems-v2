package com.energy.device.lifecycle.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.device.lifecycle.DeviceLifecycleEvent;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface DeviceLifecycleEventMapper extends BaseMapper<DeviceLifecycleEvent> {
}
