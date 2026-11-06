package com.energy.alert.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.alert.entity.AlertRecord;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 告警记录 Mapper。
 */
public interface AlertRecordMapper extends BaseMapper<AlertRecord> {

    /**
     * 查询"设备已离线/停报超时"的未恢复告警：
     * 关联设备最近遥测时间早于 OFFLINE_THRESHOLD（或设备已删除），
     * 由 {@code AlertTimeoutRecoveryJob} 自动恢复，避免停报后旧告警永久挂 active
     * （第三轮走查 C4：历史告警无期限 active 导致告警中心/平台概览数字失真）。
     *
     * @return 超时未恢复的告警记录
     */
    @Select("""
            SELECT ar.* FROM alert_record ar
            LEFT JOIN device_instance d ON ar.device_id = d.id
            WHERE ar.status IN ('active', 'ack') AND ar.recover_time IS NULL
              AND (d.id IS NULL OR d.sn IS NULL OR NOT EXISTS (
                SELECT 1 FROM device_telemetry t
                WHERE t.device_sn = d.sn AND t.time >= NOW() - INTERVAL '30 MINUTES'
              ))
            """)
    List<AlertRecord> selectTimeoutActive();
}
