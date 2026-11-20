package com.energy.evcs.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.context.TenantContext;
import com.energy.evcs.entity.ChargeSession;
import com.energy.evcs.mapper.ChargeSessionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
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

    /**
     * 扫描一轮：驱动全部充电桩的会话状态机。由 30 秒调度调用，单桩失败不影响其余桩。
     */
    public void scan() {
        // 逐桩取最新 chargingPower 读数（桩数量有限：全站个位数~数十，两步查询可控）
        List<Map<String, Object>> chargers = jdbc.queryForList(
                "SELECT d.id AS device_id, d.sn, d.tenant_id, d.site_id "
                        + "FROM device_instance d JOIN product_template p ON p.id = d.product_id "
                        + "WHERE d.deleted = 0 AND p.category = 'charger'");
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
            log.info("充电会话结束: sn={} session={} kWh={} fee={}", c.getDeviceSn(), c.getId(), kwh, total);
        } else {
            log.info("charge session finish skipped (evidence changed or already finished): sn={} session={}",
                    c.getDeviceSn(), c.getId());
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
        qw.orderByAsc(ChargeSession::getStatus).orderByDesc(ChargeSession::getStartTime);
        List<ChargeSession> all = sessionMapper.selectList(qw);
        // 数据量小（每桩每日会话个位数）直接内存分页，与全站扫描量级匹配；
        // from 钳非负（R134 实证：page=0 会算出 -5 穿透 subList 炸 500）
        int from = (int) Math.max(0, (page - 1) * size);
        List<ChargeSession> slice = from >= all.size() ? List.of() : all.subList(from, (int) Math.min(all.size(), from + size));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", slice);
        out.put("total", all.size());
        return out;
    }

    private static Long currentTenantId() {
        Long t = TenantContext.getTenantId();
        return t == null ? 1L : t;
    }
}
