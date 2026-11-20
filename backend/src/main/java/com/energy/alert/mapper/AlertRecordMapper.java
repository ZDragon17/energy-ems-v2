package com.energy.alert.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.alert.entity.AlertRecord;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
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
            LEFT JOIN device_instance d ON d.id = ar.device_id
            WHERE ar.status IN ('active', 'ack') AND ar.recover_time IS NULL
              AND (d.id IS NULL OR d.sn IS NULL OR NOT EXISTS (
                SELECT 1 FROM device_telemetry t
                WHERE t.device_sn = d.sn AND t.time >= NOW() - INTERVAL '30 MINUTES'
              ))
            """)
    List<AlertRecord> selectTimeoutActive();

    /**
     * 活跃窗口去重插入（V74 部分唯一索引 idx_alert_active_dedup 的应用面）：
     * 同一 (rule_id, device_id) 已有 active/ack 行时跳过插入并返回 0。
     * null 键行不受索引约束（与去重查询口径一致：rule_id 为 null 的记录本就不参与去重）。
     * useGeneratedKeys 回填 id 供调用方推送使用。
     *
     * @return 1=本调用创建；0=他实例/先前评估已创建（冲突跳过）
     */
    @Insert("""
            INSERT INTO alert_record
                (tenant_id, site_id, device_id, rule_id, level, metric, value, message,
                 status, occur_time)
            VALUES
                (#{r.tenantId}, #{r.siteId}, #{r.deviceId}, #{r.ruleId}, #{r.level}, #{r.metric},
                 #{r.value}, #{r.message}, 'active', #{r.occurTime})
            ON CONFLICT (rule_id, device_id) WHERE status IN ('active', 'ack') DO NOTHING
            """)
    @Options(useGeneratedKeys = true, keyProperty = "r.id", keyColumn = "id")
    int insertOnConflictSkip(@Param("r") AlertRecord r);

    /**
     * 停报超时恢复：UPDATE 内联离线资格原子复验（v4.1 §4）——
     * 设备在候选查询后恢复上报（device_telemetry 30 分钟窗有新帧）时 0 行跳过，
     * 恢复原因 timeout 记入 recover_reason；仍条件限定 active/ack + recover_time IS NULL（幂等）。
     *
     * @return 1=本调用完成恢复；0=已被并发路径恢复或设备已恢复上报
     */
    @Update("""
            UPDATE alert_record SET
                status = 'recovered', recover_time = #{now}, recover_reason = 'timeout'
            WHERE id = #{id} AND status IN ('active', 'ack') AND recover_time IS NULL
              AND NOT EXISTS (
                SELECT 1 FROM device_telemetry t
                JOIN device_instance d ON d.id = alert_record.device_id
                WHERE t.device_sn = d.sn AND t.time >= NOW() - INTERVAL '30 MINUTES'
              )
            """)
    int recoverTimeoutAtomic(@Param("id") Long id, @Param("now") LocalDateTime now);
}
