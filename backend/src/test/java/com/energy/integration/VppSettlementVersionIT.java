package com.energy.integration;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.vpp.dto.CorrectionDispatchInput;
import com.energy.vpp.dto.CorrectionPreviewRequest;
import com.energy.vpp.dto.CorrectionPreviewResult;
import com.energy.vpp.dto.CorrectionSubmitRequest;
import com.energy.vpp.dto.DispatchRequest;
import com.energy.vpp.dto.SigningRequest;
import com.energy.vpp.entity.VppSettlement;
import com.energy.vpp.entity.VppSigning;
import com.energy.vpp.service.VppDispatchService;
import com.energy.vpp.service.VppSettlementService;
import com.energy.vpp.service.VppSigningService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VPP 结算历史版本/更正/解约生效日集成测试（G2-C）。
 *
 * <p>真库：Zonky 临时 PG + Flyway 全量迁移（含 V62）。覆盖：零量首结→普通补录 409→
 * 显式更正差额 50；历史版本可查、默认列表仅 current；requestId/版本冲突/并发；
 * 跨租户/父子ID；解约有效期/未知日期/终止后；缺快照更正 422。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class VppSettlementVersionIT extends AbstractIT {

    private static final long SITE_A = 9891L;
    private static final long SITE_B = 9892L;
    /** 本类专用 signing id 区间，便于安全清理 */
    private static final long ID_MIN = 9901L;
    private static final long ID_MAX = 9920L;

    @Autowired
    private VppSettlementService settlementService;
    @Autowired
    private VppDispatchService dispatchService;
    @Autowired
    private VppSigningService signingService;

    @BeforeEach
    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM vpp_settlement WHERE signing_id BETWEEN ? AND ?", ID_MIN, ID_MAX);
        jdbcTemplate.update("DELETE FROM vpp_dispatch WHERE signing_id BETWEEN ? AND ?", ID_MIN, ID_MAX);
        jdbcTemplate.update("DELETE FROM vpp_signing WHERE id BETWEEN ? AND ?", ID_MIN, ID_MAX);
        TenantContext.clear();
    }

    @Test
    @DisplayName("零量首结→普通补录409→显式加100kW×1h按原价0.5修订差额50")
    void zeroSettlementThenExplicitCorrectionDelta50() {
        insertSigning(9901L, SITE_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                new BigDecimal("15"), new BigDecimal("0.5"));

        VppSettlement v1 = settlementService.settle(9901L, "2026-10");
        assertEquals(1, v1.getBillVersion());
        assertEquals(VppSettlementService.LIFECYCLE_CURRENT, v1.getLifecycle());
        assertEquals(0, new BigDecimal("7500.00").compareTo(v1.getCapacityCompensation()));
        assertEquals(0, BigDecimal.ZERO.compareTo(v1.getEnergyCompensation()));
        assertEquals(0, new BigDecimal("7500.00").compareTo(v1.getTotal()));
        assertNotNull(v1.getInputSnapshot());
        assertNotNull(v1.getCreatedAt());

        // 已结算月份普通补录 → 409，不产生“补成功但未入凭据”
        BusinessException dispatchRejected = assertThrows(BusinessException.class,
                () -> dispatchService.create(dispatchReq(9901L, LocalDate.of(2026, 10, 10), "100", "1")));
        assertEquals(409, dispatchRejected.getCode());
        assertEquals(0, countDispatches(9901L));

        // 签约改价不应影响原单快照单价
        jdbcTemplate.update("UPDATE vpp_signing SET energy_price_per_kwh = 9 WHERE id = 9901");

        CorrectionPreviewRequest previewReq = previewReq("补录10月调度",
                List.of(addition(LocalDate.of(2026, 10, 5), "100", "1")), List.of());
        CorrectionPreviewResult preview = settlementService.preview(v1.getId(), previewReq);
        assertEquals(64, preview.getInputFingerprint().length());
        assertEquals(1, preview.getOriginalVersion());
        assertEquals(0, new BigDecimal("7500.00").compareTo(preview.getOriginalTotal()));
        assertEquals(0, new BigDecimal("7550.00").compareTo(preview.getNewTotal()));
        assertEquals(0, new BigDecimal("50.00").compareTo(preview.getDelta()));
        // 预览不写业务表
        assertEquals(1, countSettlements(9901L));
        assertEquals(0, countDispatches(9901L));

        VppSettlement v2 = settlementService.correct(v1.getId(),
                submitReq(UUID.randomUUID().toString(), 1, preview.getInputFingerprint(),
                        previewReq));
        assertEquals(2, v2.getBillVersion());
        assertEquals(VppSettlementService.LIFECYCLE_CURRENT, v2.getLifecycle());
        assertEquals(v1.getId(), v2.getReversedOf());
        assertEquals(0, new BigDecimal("50.00").compareTo(v2.getEnergyCompensation()));
        assertEquals(0, new BigDecimal("7550.00").compareTo(v2.getTotal()));
        assertEquals(0, new BigDecimal("0.5").compareTo(v2.getEnergyPriceUsed()),
                "沿原单快照单价，不因当前签约改价漂移");
        assertNotNull(v2.getRequestId());
        assertEquals("补录10月调度", v2.getCorrectionReason());
        assertNotNull(v2.getCreatedAt());

        // 原版本保留为 superseded
        assertEquals(VppSettlementService.LIFECYCLE_SUPERSEDED,
                jdbcTemplate.queryForObject("SELECT lifecycle FROM vpp_settlement WHERE id = ?",
                        String.class, v1.getId()));

        // 默认列表只返回 current；历史版本显式可查（billVersion 降序）
        List<VppSettlement> currentOnly = settlementService.list(9901L);
        assertEquals(1, currentOnly.size());
        assertEquals(v2.getId(), currentOnly.get(0).getId());

        List<VppSettlement> versions = settlementService.versions(v1.getId());
        assertEquals(2, versions.size());
        assertEquals(2, versions.get(0).getBillVersion());
        assertEquals(1, versions.get(1).getBillVersion());
        assertEquals(0, new BigDecimal("7500.00").compareTo(versions.get(1).getTotal()),
                "历史原单金额不变");

        // 补录行已落库，后续修订可继续累计
        assertEquals(1, countDispatches(9901L));
    }

    @Test
    @DisplayName("requestId 幂等/内容冲突、expectedVersion 冲突、旧版本不可再修订")
    void requestIdempotencyAndVersionConflicts() {
        insertSigning(9902L, SITE_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                new BigDecimal("15"), new BigDecimal("0.5"));
        VppSettlement v1 = settlementService.settle(9902L, "2026-09");

        CorrectionPreviewRequest req = previewReq("首次修订",
                List.of(addition(LocalDate.of(2026, 9, 5), "100", "1")), List.of());
        CorrectionPreviewResult preview = settlementService.preview(v1.getId(), req);
        String requestId = UUID.randomUUID().toString();

        VppSettlement v2 = settlementService.correct(v1.getId(),
                submitReq(requestId, 1, preview.getInputFingerprint(), req));

        // 重复 requestId 同内容 → 返回同一新单
        VppSettlement replay = settlementService.correct(v1.getId(),
                submitReq(requestId, 1, preview.getInputFingerprint(), req));
        assertEquals(v2.getId(), replay.getId());
        assertEquals(2, countSettlements(9902L));

        // 重复 requestId 不同内容 → 409
        CorrectionSubmitRequest different = submitReq(requestId, 1,
                preview.getInputFingerprint(), previewReq("首次修订",
                        List.of(addition(LocalDate.of(2026, 9, 6), "200", "1")), List.of()));
        assertEquals(409, assertThrows(BusinessException.class,
                () -> settlementService.correct(v1.getId(), different)).getCode());

        // 旧 expectedVersion → 409
        CorrectionPreviewRequest req2 = previewReq("第二次修订",
                List.of(addition(LocalDate.of(2026, 9, 7), "50", "1")), List.of());
        CorrectionPreviewResult preview2 = settlementService.preview(v2.getId(), req2);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> settlementService.correct(v2.getId(),
                        submitReq(UUID.randomUUID().toString(), 1, preview2.getInputFingerprint(), req2))).getCode());

        // 旧 superseded 版本不可再修订 → 409
        CorrectionPreviewResult previewOld = settlementService.preview(v2.getId(),
                previewReq("针对旧版本", List.of(addition(LocalDate.of(2026, 9, 7), "50", "1")), List.of()));
        assertEquals(409, assertThrows(BusinessException.class,
                () -> settlementService.correct(v1.getId(),
                        submitReq(UUID.randomUUID().toString(), 1,
                                previewOld.getInputFingerprint(), previewReq("针对旧版本",
                                        List.of(addition(LocalDate.of(2026, 9, 7), "50", "1")), List.of())))).getCode());

        // 正常第二次修订 v2→v3
        VppSettlement v3 = settlementService.correct(v2.getId(),
                submitReq(UUID.randomUUID().toString(), 2, preview2.getInputFingerprint(), req2));
        assertEquals(3, v3.getBillVersion());
        assertEquals(1, settlementService.list(9902L).size());
        assertEquals(3, settlementService.versions(v1.getId()).size());
    }

    @Test
    @DisplayName("冲销保留原调度行并扣减；跨签约/跨月/重复冲销拒绝")
    void voidDispatchKeepsRowAndSubtracts() {
        insertSigning(9903L, SITE_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                new BigDecimal("15"), new BigDecimal("0.5"));
        Long dispatchId = insertDispatch(9903L, LocalDate.of(2026, 8, 10), "100", "1");

        VppSettlement v1 = settlementService.settle(9903L, "2026-08");
        assertEquals(0, new BigDecimal("50.00").compareTo(v1.getEnergyCompensation()));

        CorrectionPreviewRequest voidReq = previewReq("撤销误录调度", List.of(), List.of(dispatchId));
        CorrectionPreviewResult preview = settlementService.preview(v1.getId(), voidReq);
        assertEquals(0, new BigDecimal("-50.00").compareTo(preview.getDelta()));
        assertEquals(0, BigDecimal.ZERO.compareTo(preview.getNewEnergyCompensation()));

        VppSettlement v2 = settlementService.correct(v1.getId(),
                submitReq(UUID.randomUUID().toString(), 1, preview.getInputFingerprint(), voidReq));
        assertEquals(0, BigDecimal.ZERO.compareTo(v2.getEnergyCompensation()), "冲销后新能源补偿应为 0（50 − 50）");

        // 原调度行保留，仅置 voided=true
        assertEquals(Boolean.TRUE, jdbcTemplate.queryForObject(
                "SELECT voided FROM vpp_dispatch WHERE id = ?", Boolean.class, dispatchId));

        // 重复冲销 → 409
        assertEquals(409, assertThrows(BusinessException.class,
                () -> settlementService.preview(v2.getId(), voidReq)).getCode());

        // 跨签约调度ID → 400
        insertSigning(9904L, SITE_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                new BigDecimal("15"), new BigDecimal("0.5"));
        Long otherDispatch = insertDispatch(9904L, LocalDate.of(2026, 8, 11), "10", "1");
        assertEquals(400, assertThrows(BusinessException.class,
                () -> settlementService.preview(v2.getId(),
                        previewReq("跨签约冲销", List.of(), List.of(otherDispatch)))).getCode());

        // 补录月份不一致 → 400
        assertEquals(400, assertThrows(BusinessException.class,
                () -> settlementService.preview(v2.getId(),
                        previewReq("跨月补录", List.of(addition(LocalDate.of(2026, 9, 1), "10", "1")), List.of()))).getCode());
    }

    @Test
    @DisplayName("缺输入快照的历史单只能查询，更正 422")
    void legacySettlementWithoutSnapshotCorrectionRejected() {
        insertSigning(9905L, SITE_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                new BigDecimal("15"), new BigDecimal("0.5"));
        Long legacyId = jdbcTemplate.queryForObject(
                "INSERT INTO vpp_settlement (signing_id, period, capacity_compensation, "
                        + "energy_compensation, total) VALUES (9905, '2026-07', 7500, 0, 7500) "
                        + "RETURNING id", Long.class);

        CorrectionPreviewRequest req = previewReq("修订旧单",
                List.of(addition(LocalDate.of(2026, 7, 5), "100", "1")), List.of());
        assertEquals(422, assertThrows(BusinessException.class,
                () -> settlementService.preview(legacyId, req)).getCode());
    }

    @Test
    @DisplayName("解约生效日后不可结算/补录；终止前合法月可结算；未知日期仅查历史")
    void terminationEffectiveDateSemantics() {
        insertSigning(9906L, SITE_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                new BigDecimal("15"), new BigDecimal("0.5"));

        VppSigning terminated = signingService.terminate(9906L, LocalDate.of(2026, 10, 1), "到期解约");
        assertEquals("terminated", terminated.getStatus());
        assertEquals(LocalDate.of(2026, 10, 1), terminated.getTerminationEffectiveDate());

        // 同日期重试幂等
        VppSigning retried = signingService.terminate(9906L, LocalDate.of(2026, 10, 1), "重复提交");
        assertEquals(terminated.getTerminationEffectiveDate(), retried.getTerminationEffectiveDate());

        // 终止后月份不可结算，终止前合法月份仍可结算
        assertEquals(400, assertThrows(BusinessException.class,
                () -> settlementService.settle(9906L, "2026-10")).getCode());
        VppSettlement sep = settlementService.settle(9906L, "2026-09");
        assertEquals(0, new BigDecimal("7500.00").compareTo(sep.getTotal()));

        // 终止后补录日期 → 400
        assertEquals(400, assertThrows(BusinessException.class,
                () -> dispatchService.create(dispatchReq(9906L, LocalDate.of(2026, 10, 5), "10", "1"))).getCode());

        // 与已存在有效结算冲突的不同生效日 → 409（不隐式冲正）
        assertEquals(409, assertThrows(BusinessException.class,
                () -> signingService.terminate(9906L, LocalDate.of(2026, 9, 15), "改日期")).getCode());

        // 历史 terminated 且无生效日：仅可查询历史，结算/补录拒绝
        jdbcTemplate.update("INSERT INTO vpp_signing (id, tenant_id, site_id, adjustable_kw, "
                + "start_date, end_date, status) VALUES (9907, 1, ?, 500, DATE '2026-01-01', "
                + "DATE '2026-12-31', 'terminated')", SITE_A);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> settlementService.settle(9907L, "2026-08")).getCode());
        assertEquals(409, assertThrows(BusinessException.class,
                () -> dispatchService.create(dispatchReq(9907L, LocalDate.of(2026, 8, 5), "10", "1"))).getCode());

        // 旧 PUT status=terminated 无生效日 → 409 引导新入口
        insertSigning(9908L, SITE_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                new BigDecimal("15"), new BigDecimal("0.5"));
        SigningRequest legacyTerminate = new SigningRequest();
        legacyTerminate.setSiteId(SITE_A);
        legacyTerminate.setAdjustableKw(new BigDecimal("500"));
        legacyTerminate.setStatus("terminated");
        assertEquals(409, assertThrows(BusinessException.class,
                () -> signingService.update(9908L, legacyTerminate)).getCode());

        // 有调度/结算历史禁止删除
        assertEquals(409, assertThrows(BusinessException.class,
                () -> signingService.delete(9906L)).getCode());
    }

    @Test
    @DisplayName("并发修订：最多一个 current，另一请求 409")
    void concurrentCorrectionsLeaveSingleCurrent() throws Exception {
        insertSigning(9909L, SITE_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                new BigDecimal("15"), new BigDecimal("0.5"));
        insertDispatch(9909L, LocalDate.of(2026, 6, 10), "100", "1");
        VppSettlement v1 = settlementService.settle(9909L, "2026-06");

        CorrectionPreviewRequest reqA = previewReq("并发A",
                List.of(addition(LocalDate.of(2026, 6, 11), "50", "1")), List.of());
        CorrectionPreviewRequest reqB = previewReq("并发B",
                List.of(addition(LocalDate.of(2026, 6, 12), "20", "1")), List.of());
        String fpA = settlementService.preview(v1.getId(), reqA).getInputFingerprint();
        String fpB = settlementService.preview(v1.getId(), reqB).getInputFingerprint();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> a = pool.submit(() -> {
                await(start);
                return settlementService.correct(v1.getId(),
                        submitReq(UUID.randomUUID().toString(), 1, fpA, reqA));
            });
            Future<?> b = pool.submit(() -> {
                await(start);
                return settlementService.correct(v1.getId(),
                        submitReq(UUID.randomUUID().toString(), 1, fpB, reqB));
            });
            start.countDown();

            int success = 0;
            List<Throwable> errors = new ArrayList<>();
            for (Future<?> f : List.of(a, b)) {
                try {
                    f.get(30, TimeUnit.SECONDS);
                    success++;
                } catch (java.util.concurrent.ExecutionException e) {
                    errors.add(e.getCause());
                }
            }
            assertEquals(1, success, "并发修订只允许一个成功");
            assertEquals(1, errors.size());
            assertTrue(errors.get(0) instanceof BusinessException,
                    "失败方应为业务异常: " + errors.get(0));
            assertEquals(409, ((BusinessException) errors.get(0)).getCode());
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM vpp_settlement WHERE signing_id = 9909 AND lifecycle = 'current'",
                Integer.class));
        assertEquals(2, countSettlements(9909L));
    }

    @Test
    @DisplayName("跨租户站点隔离 + 父子资源/不存在ID 校验")
    void tenantAndParentChildGuards() {
        insertSigning(9910L, SITE_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                new BigDecimal("15"), new BigDecimal("0.5"));
        VppSettlement v1 = settlementService.settle(9910L, "2026-05");

        TenantContext.setVisibleSiteIds(Set.of(SITE_B));
        assertThrows(SecurityException.class, () -> settlementService.settle(9910L, "2026-04"));
        assertThrows(SecurityException.class, () -> settlementService.versions(v1.getId()));
        assertThrows(SecurityException.class, () -> settlementService.preview(v1.getId(),
                previewReq("越权", List.of(addition(LocalDate.of(2026, 5, 5), "10", "1")), List.of())));
        assertThrows(SecurityException.class, () -> dispatchService.create(
                dispatchReq(9910L, LocalDate.of(2026, 5, 6), "10", "1")));
        TenantContext.clear();

        // 不存在的结算ID → 404
        assertEquals(404, assertThrows(BusinessException.class,
                () -> settlementService.versions(999999L)).getCode());

        // 父子：补录日期必须与结算月份一致（同 signing 不同月）
        assertEquals(400, assertThrows(BusinessException.class,
                () -> settlementService.preview(v1.getId(),
                        previewReq("跨月", List.of(addition(LocalDate.of(2026, 6, 1), "10", "1")), List.of()))).getCode());
    }

    @Test
    @DisplayName("只结算已结束月份：当月结算 409")
    void unfinishedMonthRejected() {
        insertSigning(9911L, SITE_A, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                new BigDecimal("15"), new BigDecimal("0.5"));
        assertEquals(409, assertThrows(BusinessException.class,
                () -> settlementService.settle(9911L, YearMonth.now().toString())).getCode());
    }

    // ---------------------------------------------------------------------
    // helpers
    // ---------------------------------------------------------------------

    private void insertSigning(long id, long siteId, LocalDate start, LocalDate end,
                               BigDecimal capacityPrice, BigDecimal energyPrice) {
        jdbcTemplate.update("INSERT INTO vpp_signing (id, tenant_id, site_id, adjustable_kw, "
                        + "capacity_price_per_kw, energy_price_per_kwh, start_date, end_date, status) "
                        + "VALUES (?, 1, ?, 500, ?, ?, ?::date, ?::date, 'signed')",
                id, siteId, capacityPrice, energyPrice, start.toString(), end.toString());
    }

    private Long insertDispatch(long signingId, LocalDate date, String reductionKw, String hours) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO vpp_dispatch (signing_id, dispatch_date, reduction_kw, hours) "
                        + "VALUES (?, ?::date, ?, ?) RETURNING id",
                Long.class, signingId, date.toString(), new BigDecimal(reductionKw), new BigDecimal(hours));
    }

    private int countSettlements(long signingId) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM vpp_settlement WHERE signing_id = ?", Integer.class, signingId);
        return n == null ? 0 : n;
    }

    private int countDispatches(long signingId) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM vpp_dispatch WHERE signing_id = ?", Integer.class, signingId);
        return n == null ? 0 : n;
    }

    private static DispatchRequest dispatchReq(long signingId, LocalDate date, String kw, String hours) {
        DispatchRequest req = new DispatchRequest();
        req.setSigningId(signingId);
        req.setDispatchDate(date);
        req.setReductionKw(new BigDecimal(kw));
        req.setHours(new BigDecimal(hours));
        return req;
    }

    private static CorrectionDispatchInput addition(LocalDate date, String kw, String hours) {
        CorrectionDispatchInput input = new CorrectionDispatchInput();
        input.setDispatchDate(date);
        input.setReductionKw(new BigDecimal(kw));
        input.setHours(new BigDecimal(hours));
        return input;
    }

    private static CorrectionPreviewRequest previewReq(String reason,
                                                       List<CorrectionDispatchInput> additions,
                                                       List<Long> voidIds) {
        CorrectionPreviewRequest req = new CorrectionPreviewRequest();
        req.setReason(reason);
        req.setAdditions(additions);
        req.setVoidDispatchIds(voidIds);
        return req;
    }

    private static CorrectionSubmitRequest submitReq(String requestId, int expectedVersion,
                                                     String fingerprint, CorrectionPreviewRequest source) {
        CorrectionSubmitRequest req = new CorrectionSubmitRequest();
        req.setReason(source.getReason());
        req.setAdditions(source.getAdditions());
        req.setVoidDispatchIds(source.getVoidDispatchIds());
        req.setRequestId(requestId);
        req.setExpectedVersion(expectedVersion);
        req.setInputFingerprint(fingerprint);
        return req;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
