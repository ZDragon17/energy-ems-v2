package com.energy.iot.ota.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.iot.ota.Firmware;
import org.apache.ibatis.annotations.Mapper;

/**
 * Firmware Mapper。
 */
@Mapper
public interface FirmwareMapper extends BaseMapper<Firmware> {
}
