package com.energy.evcs.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.evcs.entity.ChargeSession;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 充电会话 Mapper。
 */
public interface ChargeSessionMapper extends BaseMapper<ChargeSession> {

    /**
     * 开单去重插入（V75 部分唯一索引 idx_charge_session_device_charging 的应用面）：
     * 该设备已有 charging 会话时跳过返回 0（他实例/前一轮扫描已开单）。
     * create_time/update_time 走表默认 now()。
     *
     * @return 1=本调用创建；0=冲突跳过
     */
    @Insert("""
            INSERT INTO charge_session
                (tenant_id, site_id, device_id, device_sn, status, start_time, start_kwh)
            VALUES
                (#{tenantId}, #{siteId}, #{deviceId}, #{deviceSn}, 'charging', #{startTime}, #{startKwh})
            ON CONFLICT (device_id) WHERE status = 'charging' DO NOTHING
            """)
    int insertOnConflictSkip(@Param("tenantId") Long tenantId, @Param("siteId") Long siteId,
                             @Param("deviceId") Long deviceId, @Param("deviceSn") String deviceSn,
                             @Param("startTime") LocalDateTime startTime, @Param("startKwh") BigDecimal startKwh);

    /**
     * 跟踪累计读数（单调）：仅当新读数更大时更新，防中途采样回落；单条 UPDATE 天然 CAS。
     *
     * @return 1=已更新到更大值；0=读数未超过当前值
     */
    @Update("""
            UPDATE charge_session SET end_kwh = #{endKwh}, update_time = now()
            WHERE id = #{id} AND status = 'charging'
              AND (COALESCE(end_kwh, start_kwh) IS NULL OR COALESCE(end_kwh, start_kwh) < #{endKwh})
            """)
    int bumpEndKwhIfGreater(@Param("id") Long id, @Param("endKwh") BigDecimal endKwh);

    /**
     * 结算原子 UPDATE（v4.1 V75 核心）：
     * <ul>
     *   <li>谓词=会话 id + status='charging' CAS（整实体回写竞态消除）；</li>
     *   <li>结算 UPDATE 的语句快照中，最近两分钟必须没有正功率。语句开始前已提交的
     *       新活动会拦住结算。遥测在语句运行期间提交时，下一轮扫描才会读到。</li>
     *   <li>费用四列（energy_kwh/elec_fee/service_fee/total_fee）+ end_kwh/end_time/stop_reason
     *       一次写齐，不依赖先读后写。</li>
     * </ul>
     *
     * @return 1=结算完成；0=证据失效（新正功率帧）或已被并发结算
     */
    @Update("""
            UPDATE charge_session SET
                status = 'finished', end_time = #{endTime}, end_kwh = #{endKwh},
                energy_kwh = #{energyKwh}, elec_fee = #{elecFee}, service_fee = #{serviceFee},
                total_fee = #{totalFee}, stop_reason = #{stopReason}, update_time = now()
            WHERE id = #{id} AND status = 'charging'
              AND NOT EXISTS (
                SELECT 1 FROM device_telemetry t
                WHERE t.device_sn = #{deviceSn} AND t.metric = 'chargingPower'
                  AND t.value > 0 AND t.time >= now() - interval '2 minutes'
              )
            """)
    int finishAtomic(@Param("id") Long id, @Param("deviceSn") String deviceSn,
                     @Param("endTime") LocalDateTime endTime, @Param("endKwh") BigDecimal endKwh,
                     @Param("energyKwh") BigDecimal energyKwh, @Param("elecFee") BigDecimal elecFee,
                     @Param("serviceFee") BigDecimal serviceFee, @Param("totalFee") BigDecimal totalFee,
                     @Param("stopReason") String stopReason);
}
