package com.energy.integration;

import com.energy.billing.engine.TariffSnapshotService;
import com.energy.billing.entity.BillDaily;
import com.energy.billing.service.BillDailyService;
import com.energy.billing.service.BillTrace;
import com.energy.billing.engine.TariffVersionSnapshot;
import com.energy.common.exception.BusinessException;
import com.energy.tariff.service.TariffSnapshotView;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 快照解析口径：账期日用「当日生效方案」的快照，且改价不回溯。
 *
 * <p>夹具：独占站点 9301，方案 A 生效 2026-02-01（需量 30），方案 B 生效 2026-06-01（需量 40）；
 * 默认方案（site 0，V2 种子）生效 2026-01-01，需量 38。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class TariffSnapshotResolutionIT extends AbstractIT {

    private static final long SITE = 9301L;

    @Autowired
    private TariffSnapshotService snapshotService;

    @Autowired
    private com.energy.tariff.service.TariffSchemeService schemeService;

    @Autowired
    private BillDailyService billDailyService;

    private long schemeA;
    private long schemeB;

    /** F4 计量契约：正式日账单要求站点有可用电表——固定电表夹具（设备+遥测随用例清理） */
    private static final long METER_DEVICE_ID = 9302L;
    private static final long METER_PRODUCT_ID = 3L; // V2 种子：智能电表
    private static final String METER_SN = "TAR-IT-METER-001";

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type) VALUES (?, 1, '快照对账站', 'factory')", SITE);
        // F4 计量契约：compute 要求站点有可用电表，先铺电表夹具（含全天 60min 内整点遥测）
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", METER_SN);
        jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", METER_DEVICE_ID);
        jdbcTemplate.update(
                "INSERT INTO device_instance (id, tenant_id, site_id, product_id, sn, name, protocol, status, deleted) "
                        + "VALUES (?, 1, ?, ?, ?, '快照对账电表', 'mqtt', 'online', 0)",
                METER_DEVICE_ID, SITE, METER_PRODUCT_ID, METER_SN);
        for (int h = 0; h <= 24; h++) {
            jdbcTemplate.update(
                    "INSERT INTO device_telemetry(time, device_sn, metric, value) VALUES (?, ?, 'importKwh', ?)",
                    java.sql.Timestamp.valueOf(java.time.LocalDate.of(2026, 6, 10).atStartOfDay().plusHours(h)),
                    METER_SN, new BigDecimal(100L + 10L * h));
        }
        schemeA = insertScheme("A", LocalDate.of(2026, 2, 1), "0.5000", "30.0000");
        schemeB = insertScheme("B", LocalDate.of(2026, 6, 1), "0.9000", "40.0000");
    }

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("DELETE FROM bill_item WHERE bill_type = 'daily' AND bill_id IN "
                + "(SELECT id FROM bill_daily WHERE site_id = ?)", SITE);
        jdbcTemplate.update("DELETE FROM bill_daily WHERE site_id = ?", SITE);
        jdbcTemplate.update("DELETE FROM tariff_version_snapshot WHERE site_id = ?", SITE);
        jdbcTemplate.update("DELETE FROM tariff_tou_period WHERE scheme_id IN (?, ?)", schemeA, schemeB);
        jdbcTemplate.update("DELETE FROM tariff_demand WHERE scheme_id IN (?, ?)", schemeA, schemeB);
        jdbcTemplate.update("DELETE FROM device_telemetry WHERE device_sn = ?", METER_SN);
        jdbcTemplate.update("DELETE FROM device_instance WHERE id = ?", METER_DEVICE_ID);
        jdbcTemplate.update("DELETE FROM tariff_scheme WHERE id IN (?, ?)", schemeA, schemeB);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", SITE);
    }

    /** 复现 F1：旧方案已快照后，新方案生效日之后的账期必须用新方案 */
    @Test
    void laterSchemeTakesEffectAfterEarlierSnapshotExists() {
        assertEquals(schemeA, snapshotService.resolveSnapshot(SITE, LocalDate.of(2026, 3, 10)).getSchemeId());

        TariffVersionSnapshot june = snapshotService.resolveSnapshot(SITE, LocalDate.of(2026, 6, 10));
        assertEquals(schemeB, june.getSchemeId(), "6 月账期应使用方案 B");
        assertDemand("40", snapshotService.findForDate(SITE, LocalDate.of(2026, 6, 10)));
    }

    /** 改价前一天 / 改价当天 / 站点方案生效前（落默认方案）/ 默认方案也未生效 */
    @Test
    void boundaryDatesResolveToSchemeEffectiveOnThatDay() {
        // 先出晚账期，再回补早账期，顺序不影响口径
        assertEquals(schemeB, snapshotService.resolveSnapshot(SITE, LocalDate.of(2026, 6, 1)).getSchemeId());
        assertEquals(schemeA, snapshotService.resolveSnapshot(SITE, LocalDate.of(2026, 5, 31)).getSchemeId());
        assertEquals(1L, snapshotService.resolveSnapshot(SITE, LocalDate.of(2026, 1, 15)).getSchemeId(),
                "站点方案生效前应落默认方案");
        assertDemand("38", snapshotService.findForDate(SITE, LocalDate.of(2026, 1, 15)));
        assertDemand("30", snapshotService.findForDate(SITE, LocalDate.of(2026, 5, 31)));

        assertThrows(BusinessException.class,
                () -> snapshotService.resolveSnapshot(SITE, LocalDate.of(2025, 12, 31)),
                "默认方案也未生效时应拒绝出账");
    }

    /** 已快照方案拒绝改价/删除，未快照方案可改；只改名称放行 */
    @Test
    void snapshottedSchemeRejectsPricingEdits() {
        snapshotService.resolveSnapshot(SITE, LocalDate.of(2026, 3, 10)); // 快照方案 A

        var demandReq = new com.energy.tariff.dto.TariffDemandRequest();
        demandReq.setPricePerKw(new BigDecimal("99"));
        demandReq.setDemandType("max");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> schemeService.addDemand(schemeA, demandReq));
        assertEquals(409, ex.getCode());
        assertThrows(BusinessException.class, () -> schemeService.delete(schemeA));

        var rename = new com.energy.tariff.dto.TariffSchemeRequest();
        rename.setSiteId(SITE);
        rename.setName("IT-9301-A-renamed");
        rename.setMode("tou");
        rename.setEffectiveDate(LocalDate.of(2026, 2, 1));
        schemeService.update(schemeA, rename);

        rename.setEffectiveDate(LocalDate.of(2026, 1, 1));
        assertThrows(BusinessException.class, () -> schemeService.update(schemeA, rename), "改生效日应拒绝");

        // B 未快照：可调需量价
        schemeService.addDemand(schemeB, demandReq);
    }

    /** 重算保留历史：旧单 superseded，新单 reversed_of 指向旧单并记录快照/任务/轮次 */
    @Test
    void recalculationSupersedesInsteadOfDeleting() {
        LocalDate day = LocalDate.of(2026, 6, 10);
        BillDaily v1 = billDailyService.generate(SITE, day, new BillTrace("daily_bill:9301:2026-06-10:1", 1, 7L));
        BillDaily v2 = billDailyService.generate(SITE, day, new BillTrace("daily_bill:9301:2026-06-10:2", 2, 7L));

        assertEquals(BillDaily.STATUS_SUPERSEDED, jdbcTemplate.queryForObject(
                "SELECT status FROM bill_daily WHERE id = ?", String.class, v1.getId()));
        assertEquals(v1.getId(), v2.getReversedOf());
        assertEquals(2, v2.getBillVersion());
        assertEquals("daily_bill:9301:2026-06-10:2", v2.getJobId());
        assertEquals(7L, v2.getGeneratedBy());
        assertEquals(snapshotService.resolveSnapshot(SITE, day).getId(), v2.getSnapshotId());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_daily WHERE site_id = ? AND bill_date = ? AND status = 'active'",
                Integer.class, SITE, day));
        assertEquals(4, jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_item WHERE bill_type = 'daily' AND bill_id IN (?, ?)",
                Integer.class, v1.getId(), v2.getId()), "新旧两单各 2 条明细均保留");
    }

    private long insertScheme(String name, LocalDate effective, String price, String demand) {
        Long id = jdbcTemplate.queryForObject(
                "INSERT INTO tariff_scheme (site_id, name, mode, effective_date) VALUES (?, ?, 'tou', ?) RETURNING id",
                Long.class, SITE, "IT-9301-" + name, effective);
        jdbcTemplate.update("INSERT INTO tariff_tou_period (scheme_id, period_type, start_time, end_time, price) "
                + "VALUES (?, 'flat', '00:00', '24:00', ?)", id, new BigDecimal(price));
        jdbcTemplate.update("INSERT INTO tariff_demand (scheme_id, price_per_kw, demand_type) VALUES (?, ?, 'max')",
                id, new BigDecimal(demand));
        return id;
    }

    private static void assertDemand(String expected, TariffSnapshotView view) {
        assertEquals(0, new BigDecimal(expected).compareTo(view.demandPricePerKw()),
                "需量电价应为 " + expected + "，实际 " + view.demandPricePerKw());
    }
}
