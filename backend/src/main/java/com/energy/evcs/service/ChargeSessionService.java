package com.energy.evcs.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.context.TenantContext;
import com.energy.enterprise.service.BusinessLedgerService;
import com.energy.evcs.entity.ChargeSession;
import com.energy.evcs.mapper.ChargeSessionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 充电会话状态机（遥测驱动）：把充电桩的瞬时功率流切成「一次一次的充电」。
 *
 * <p>建模参考 orise-charge-cloud 的充电订单（会话状态机 + 结算汇总），驱动方式适配
 * 本平台的遥测推断口径：</p>
 * <ul>
 *   <li>每 30 秒扫描全部充电桩的最新 chargingPower 读数（与桩监控页同源）；</li>
 *   <li>功率 &gt; 0 且无 open 会话 → 开会话（记 start_time / start_kwh）；</li>
 *   <li>功率 &gt; 0 且有 open 会话 → 刷新（暂存最新 end_kwh，结算时取会话内最大读数）；</li>
 *   <li>功率 = 0 且有 open 会话 → 结算（end_kwh - start_kwh × evcs_pricing 单价，状态 finished）；</li>
 *   <li>设备离线（无读数超 10 分钟）且有 open 会话 → 按最后已知读数收口（stop_reason=offline）。</li>
 * </ul>
 * <p>电量口径：chargeKwh 是<b>当日累计</b>读数（跨日清零），会话电量 = end_kwh − start_kwh，
 * end &lt; start（跨日）时按 end 计（会话跨零点后只计新一天的部分，宁可少计）。</p>
 *
 * <p><b>多实例改造（横向扩展批次 v4.1 §1 V75 + F9）</b>：</p>
 * <ul>
 *   <li>扫描事务内先取设备级咨询锁 pg_advisory_xact_lock(device_id)——双实例扫描器
 *       对同一设备串行化（锁随事务提交/回滚自动释放）；</li>
 *   <li>开单改 ON CONFLICT (device_id) WHERE status='charging'（V75 部分唯一索引）
 *       消除查-then-插双开单；</li>
 *   <li>结算改单条原子 UPDATE：内联「零确认窗内无正功率」复验 + 以会话 id 为谓词的 CAS，
 *       消除迟到写覆盖新会话与整实体回写竞态（READ COMMITTED 语句快照下，B 在 A 等行锁
 *       期间提交的新帧会让 A 的复验 0 行）。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChargeSessionService {

    /** 功率回 0 达到该分钟数才结算：过滤会话间隙的瞬时 0 抖动 */
    static final long ZERO_CONFIRM_MINUTES = 2;
    /** 离线判定：超过该分钟数无任何读数 */
    static final long OFFLINE_MINUTES = 10;

    private final ChargeSessionMapper sessionMapper;
    private final JdbcTemplate jdbc;
    private final org.springframework.transaction.support.TransactionTemplate tx;
    private final BusinessLedgerService businessLedger;

    /**
     * 扫描一轮：驱动全部充电桩的会话状态机。由 30 秒调度调用，单桩失败不影响其余桩。
     */
    public void scan() {
        // 逐桩取最新 chargingPower 读数（桩数量有限：全站个位数~数十，两步查询可控）
        List<Map<String, Object>> chargers = jdbc.queryForList(
                "SELECT d.id AS device_id, d.sn, d.tenant_id, d.site_id "
                        + "FROM device_instance d JOIN product_template p ON p.id = d.product_id "
                        // OCPP 桩由 ocpp_transaction 事务权威结算，禁止遥测推断双计费（§8.4）；
                        // modbus/mqtt/sunspec 设备 protocol 非 ocpp，行为零变化。
                        + "WHERE d.deleted = 0 AND p.category = 'charger' AND d.protocol <> 'ocpp'");
        for (Map<String, Object> ch : chargers) {
            try {
                tx.executeWithoutResult(txStatus -> driveOne(ch));
            } catch (Exception e) {
                log.warn("charge session scan failed: sn={} {}", ch.get("sn"), e.getMessage());
            }
        }
    }

    /**
     * 单桩驱动，设备级咨询锁内完成（F9）：开单/结算的查-改-写序列对双实例扫描器串行化。
     * 事务内所有 JDBC/MyBatis 操作共用同一连接（Spring 事务同步）。
     * 注：TransactionTemplate 编程式事务——scan() 内 this.driveOne() 自调用不过代理，
     * @Transactional 注解在此不生效。
     */
    private void driveOne(Map<String, Object> ch) {
        Long deviceId = ((Number) ch.get("device_id")).longValue();
        String sn = String.valueOf(ch.get("sn"));
        Long tenantId = ((Number) ch.get("tenant_id")).longValue();
        Long siteId = ((Number) ch.get("site_id")).longValue();

        // 设备级咨询锁（事务级，提交/回滚自动释放）：双实例扫描器互斥，残余仅剩
        // 「扫描事务与遥测冲刷事务的帧级交错」，由结算侧证据复验兜底。
        // pg_advisory_xact_lock 返回 void，不能 queryForObject(Long)（null 转 long 报
        // 不良类型值）——无返回值执行即可
        jdbc.query(con -> con.prepareStatement("SELECT pg_advisory_xact_lock(?)"),
                ps -> ps.setLong(1, deviceId),
                rs -> null);

        // 存在性判定而非最新值判定：模拟器（idle=0）与设备直连上报（>0）可能交错写同一桩，
        // 「最新一条」会被另一数据源覆盖导致状态机抖动/永不开会话。改为看最近 2 分钟窗口
        // 内是否存在 >0 读数（charging 活动证据），与结算的零确认窗同一时间尺度。
        LocalDateTime winStart = LocalDateTime.now().minusMinutes(ZERO_CONFIRM_MINUTES);
        Boolean activeInWin = jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM device_telemetry WHERE device_sn = ? "
                        + "AND metric = 'chargingPower' AND value > 0 AND time >= ?)",
                Boolean.class, sn, Timestamp.valueOf(winStart));
        ChargeSession open = openSession(deviceId);

        if (!Boolean.TRUE.equals(activeInWin)) {
            // 窗口内无充电活动
            if (open != null) {
                // 结束时刻取最后非零功率，电量沿用扫描时刻前的最新累计读数。
                LocalDateTime at = lastNonZeroTime(sn).orElse(LocalDateTime.now());
                BigDecimal endKwh = chargeKwhAt(sn, LocalDateTime.now());
                finish(open, at, endKwh, ChargeSession.STOP_NORMAL);
            }
            return;
        }

        if (open == null) {
            // 取窗口内首个正功率帧作为起点，唯一索引保护并发开单。
            Map<String, Object> first = jdbc.queryForMap(
                "SELECT time FROM device_telemetry WHERE device_sn = ? "
                        + "AND metric = 'chargingPower' AND value > 0 AND time >= ? "
                        + "ORDER BY time ASC LIMIT 1", sn, Timestamp.valueOf(winStart));
            LocalDateTime startTime = ((Timestamp) first.get("time")).toLocalDateTime();
            int inserted = sessionMapper.insertOnConflictSkip(tenantId, siteId, deviceId, sn, startTime,
                    chargeKwhAt(sn, startTime));
            if (inserted == 0) {
                log.info("charge session open conflict, another scan created it: sn={}", sn);
                return;
            }
            log.info("充电会话开始: sn={}", sn);
        } else {
            // 充电中只向上推进跟踪读数。结算沿用当日累计读数口径。
            BigDecimal kwhToday = chargeKwhAt(sn, LocalDateTime.now());
            int bumped = sessionMapper.bumpEndKwhIfGreater(open.getId(), kwhToday);
            if (bumped > 0) {
                log.debug("charge session tracking: sn={} session={} endKwh={}", sn, open.getId(), kwhToday);
            }
        }
    }

    /** 窗口内最后一个 >0 功率读数的时刻；无则 empty。 */
    private java.util.Optional<LocalDateTime> lastNonZeroTime(String sn) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT time FROM device_telemetry WHERE device_sn = ? AND metric = 'chargingPower' "
                        + "AND value > 0 ORDER BY time DESC LIMIT 1", sn);
        return rows.isEmpty() ? java.util.Optional.empty()
                : java.util.Optional.of(((Timestamp) rows.get(0).get("time")).toLocalDateTime());
    }

    /** 指定时刻前最近的累计读数。未收到电量读数时按零处理。 */
    private BigDecimal chargeKwhAt(String sn, LocalDateTime at) {
        List<BigDecimal> rows = jdbc.queryForList(
                "SELECT value FROM device_telemetry WHERE device_sn = ? AND metric = 'chargeKwh' "
                        + "AND time <= ? ORDER BY time DESC LIMIT 1",
                BigDecimal.class, sn, Timestamp.valueOf(at));
        return rows.isEmpty() || rows.getFirst() == null ? BigDecimal.ZERO : rows.getFirst();
    }

    /**
     * 结算：电量差 × evcs_pricing 当日生效单价（电费/服务费），跨日清零按 end 计。
     * v4.1 V75：单条原子 UPDATE——WHERE 内联「零确认窗（now-2min）内无正功率」证据复验 +
     * 会话 id + status='charging' CAS；费用列在 SET 一次写齐。
     * 0 行表示在该语句的快照中有新正功率帧，或该会话已经结算。
     */
    private void finish(ChargeSession c, LocalDateTime endTime, BigDecimal endKwh, String reason) {
        // 残余 368/371 收口（ChargeSettlementSnapshotIT 实证：旧逻辑 updated=1 错结算）：
        // PostgreSQL READ COMMITTED 下 UPDATE 阻塞等行锁时，EPQ 只重查被更新行，
        // 不会重查 WHERE 里的 NOT EXISTS 子查询——等锁期间提交的新帧对语句快照不可见。
        // 修复：先 SELECT ... FOR UPDATE 锁住会话行（等锁在此发生），拿到锁后用【独立连接】
        // 以新快照复查最近正功率帧——能看到等锁期间已提交的帧；有新帧则放弃结算。
        try {
            jdbc.queryForObject("SELECT id FROM charge_session WHERE id = ? AND status = 'charging' FOR UPDATE",
                    Long.class, c.getId());
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            log.info("charge session finish skipped (row gone or already finished): sn={} session={}",
                    c.getDeviceSn(), c.getId());
            return;
        }
        if (hasFreshPositivePowerAfterLock(c.getDeviceSn())) {
            log.info("charge session finish skipped (fresh frame seen after row lock): sn={} session={}",
                    c.getDeviceSn(), c.getId());
            return;
        }

        BigDecimal start = c.getStartKwh() == null ? BigDecimal.ZERO : c.getStartKwh();
        BigDecimal end = endKwh == null ? BigDecimal.ZERO : endKwh;
        BigDecimal kwh = end.subtract(start);
        if (kwh.signum() < 0) {
            // 跨日清零：只计新一天累计到结束的部分（宁可少计）
            kwh = end;
        }
        BigDecimal[] prices = pricingAt(c.getSiteId(), endTime.toLocalDate());
        BigDecimal elec = kwh.multiply(prices[0]).setScale(2, RoundingMode.HALF_UP);
        BigDecimal svc = kwh.multiply(prices[1]).setScale(2, RoundingMode.HALF_UP);
        BigDecimal total = elec.add(svc);
        int updated = sessionMapper.finishAtomic(c.getId(), c.getDeviceSn(), endTime, endKwh,
                kwh.setScale(2, RoundingMode.HALF_UP), elec, svc, total, reason);
        if (updated > 0) {
            businessLedger.finishCharge(c.getTenantId(), c.getSiteId(), c.getId(), endTime.toLocalDate(), total);
            log.info("充电会话结束: sn={} session={} kWh={} fee={}", c.getDeviceSn(), c.getId(), kwh, total);
        } else {
            log.info("charge session finish skipped (evidence changed or already finished): sn={} session={}",
                    c.getDeviceSn(), c.getId());
        }
    }

    /**
     * 会话行锁之后用【独立连接新快照】复查最近 ZERO_CONFIRM_MINUTES 内是否有正功率帧。
     * 与事务内 jdbc（语句快照）不同，独立连接能看到等锁期间其他事务已提交的帧，
     * 从而堵住 EPQ 不重查 NOT EXISTS 子查询的窗口。查询异常按"有新帧"保守处理
     * （宁可本轮不结算、下轮再判，也不在证据不明时结算金额）。
     */
    private boolean hasFreshPositivePowerAfterLock(String sn) {
        try (java.sql.Connection fresh = jdbc.getDataSource().getConnection();
             java.sql.PreparedStatement ps = fresh.prepareStatement(
                     "SELECT EXISTS (SELECT 1 FROM device_telemetry WHERE device_sn = ? "
                             + "AND metric = 'chargingPower' AND value > 0 AND time >= ?)")) {
            fresh.setReadOnly(true);
            ps.setString(1, sn);
            ps.setTimestamp(2, Timestamp.valueOf(LocalDateTime.now().minusMinutes(ZERO_CONFIRM_MINUTES)));
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        } catch (java.sql.SQLException e) {
            log.warn("fresh-frame recheck failed, skip settlement conservatively: sn={} cause={}",
                    sn, e.getMessage());
            return true;
        }
    }

    /** 账日当天生效的充电单价 [电费, 服务费]；无配置按 0（宁可少计，与收益装配同口径）。 */
    private BigDecimal[] pricingAt(Long siteId, java.time.LocalDate date) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT energy_price, service_price FROM evcs_pricing "
                        + "WHERE site_id = ? AND effective_date <= ? "
                        + "ORDER BY effective_date DESC, id DESC LIMIT 1",
                siteId, java.sql.Date.valueOf(date));
        if (rows.isEmpty()) {
            return new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO};
        }
        return new BigDecimal[]{
                toBd(rows.get(0).get("energy_price")), toBd(rows.get(0).get("service_price"))};
    }

    private ChargeSession openSession(Long deviceId) {
        return sessionMapper.selectOne(new LambdaQueryWrapper<ChargeSession>()
                .eq(ChargeSession::getDeviceId, deviceId)
                .eq(ChargeSession::getStatus, ChargeSession.STATUS_CHARGING)
                .orderByDesc(ChargeSession::getId)
                .last("LIMIT 1"));
    }

    private static BigDecimal toBd(Object o) {
        if (o == null) {
            return BigDecimal.ZERO;
        }
        if (o instanceof BigDecimal b) {
            return b;
        }
        return o instanceof Number n ? BigDecimal.valueOf(n.doubleValue()) : BigDecimal.ZERO;
    }

    /**
     * OCPP 事务结算（T04 唯一入账出口，由 OcppBillingBridge 调用）。
     *
     * <p>复用 {@link #pricingAt(Long, java.time.LocalDate)} 的 evcs_pricing 计价口径，
     * 不复制计费逻辑；账期锁由 OcppBillingBridge 前置判定。写一条 finished 会话供
     * 现有账单/收益报表读取，与 ocpp_transaction 并存而非两套计费。</p>
     *
     * <p>复审 M-02：插入带 {@code ocpp_transaction_id}（V94 唯一部分索引 DB 层兜底），
     * 用 {@code INSERT ... ON CONFLICT DO NOTHING} 保证重复 Ended / 数据修复重发 / 桩换
     * transactionId 只能生成 1 条；冲突时回查已有会话 id 供 markBridged 的 CAS 回填，
     * 使补偿可收敛、可重复执行。用 JdbcTemplate 原生 SQL（与 scan/driveOne 一致），
     * 不依赖 MyBatis 租户拦截器改写入站 SQL。</p>
     *
     * @param tenantId  租户ID
     * @param siteId    站点ID
     * @param deviceId  设备ID
     * @param sn        设备序列号
     * @param start     开始时间（UTC）
     * @param end       结束时间（UTC）
     * @param startKwh  起始累计读数（kWh）
     * @param endKwh    结束累计读数（kWh）
     * @param stopReason 停止原因（OCPP stoppedReason）
     * @param ocppTransactionId 来源 ocpp_transaction 主键（V94 charge_session.ocpp_transaction_id）
     * @return 唯一 charge_session 主键
     */
    @Transactional
    public Long settleFromOcpp(Long tenantId, Long siteId, Long deviceId, String sn,
                               LocalDateTime start, LocalDateTime end, BigDecimal startKwh,
                               BigDecimal endKwh, String stopReason, Long ocppTransactionId) {
        if (startKwh == null || endKwh == null || startKwh.signum() < 0 || endKwh.compareTo(startKwh) < 0) {
            return null;
        }
        BigDecimal kwh = endKwh.subtract(startKwh);
        BigDecimal[] prices = pricingAt(siteId, end.toLocalDate());
        BigDecimal elec = kwh.multiply(prices[0]).setScale(2, RoundingMode.HALF_UP);
        BigDecimal svc = kwh.multiply(prices[1]).setScale(2, RoundingMode.HALF_UP);
        BigDecimal total = elec.add(svc);
        // stop_reason 列宽 16：OCPP stoppedReason 可能更长，按既有列宽截断
        String safeStop = stopReason == null ? "ocpp" :
                (stopReason.length() > 16 ? stopReason.substring(0, 16) : stopReason);

        int inserted = jdbc.update("""
                INSERT INTO charge_session
                    (tenant_id, site_id, device_id, device_sn, status, start_time, end_time,
                     start_kwh, end_kwh, energy_kwh, elec_fee, service_fee, total_fee,
                     stop_reason, ocpp_transaction_id, create_time, update_time)
                VALUES (?, ?, ?, ?, 'finished', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now())
                ON CONFLICT (tenant_id, ocpp_transaction_id) WHERE ocpp_transaction_id IS NOT NULL DO NOTHING
                """, tenantId, siteId, deviceId, sn, Timestamp.valueOf(start), Timestamp.valueOf(end),
                startKwh, endKwh, kwh.setScale(2, RoundingMode.HALF_UP), elec, svc, total,
                safeStop, ocppTransactionId);
        // 无论本次插入还是唯一键冲突（已有该事务会话），回查拿到唯一会话 id，供
        // OcppBillingBridge.markBridged 的 CAS 回填，保证补偿可收敛、可重复执行。
        Long sessionId = jdbc.queryForObject(
                "SELECT id FROM charge_session WHERE tenant_id = ? AND ocpp_transaction_id = ?",
                Long.class, tenantId, ocppTransactionId);
        if (inserted == 1) {
            businessLedger.finishCharge(tenantId, siteId, sessionId, end.toLocalDate(), total);
        }
        log.info("OCPP 事务入账: sn={} session={} kWh={} fee={}", sn, sessionId, kwh, total);
        return sessionId;
    }

    // ==================== 查询 API ==================

    /**
     * 分页查询会话（租户与可见站点隔离）：进行中的在前，其余按开始时间倒序。
     */
    public Map<String, Object> page(Long siteId, String status, long page, long size) {
        LambdaQueryWrapper<ChargeSession> qw = new LambdaQueryWrapper<>();
        qw.eq(ChargeSession::getTenantId, currentTenantId());
        if (siteId != null && siteId != 0L) {
            TenantContext.assertSiteVisible(siteId);
            qw.eq(ChargeSession::getSiteId, siteId);
        } else {
            Set<Long> visible = TenantContext.getVisibleSiteIds();
            if (visible != null) {
                // null/0 均为默认列表；空 IN 会被省略，必须先返回空页。
                if (visible.isEmpty()) {
                    return Map.of("records", List.of(), "total", 0);
                }
                qw.in(ChargeSession::getSiteId, visible);
            }
        }
        if (status != null && !status.isBlank()) {
            qw.eq(ChargeSession::getStatus, status);
        }
        if (size <= 0) {
            return Map.of("records", List.of(), "total", sessionMapper.selectCount(qw));
        }
        qw.orderByAsc(ChargeSession::getStatus).orderByDesc(ChargeSession::getStartTime, ChargeSession::getId);
        Page<ChargeSession> result = sessionMapper.selectPage(new Page<>(Math.max(1, page), Math.min(500, size)), qw);
        return Map.of("records", result.getRecords(), "total", result.getTotal());
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
