package com.energy.integration;

import com.energy.billing.service.BillScheduleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "energy.simulator.enabled=false")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class BillingScheduleIT {

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        AbstractIT.configureProperties(registry);
        // The scheduler visits all enabled sites. Keep its writes out of the shared test database.
        String database = "billing_schedule_it";
        new JdbcTemplate(AbstractIT.POSTGRES.getPostgresDatabase()).execute("CREATE DATABASE " + database);
        registry.add("spring.datasource.url", () -> AbstractIT.POSTGRES.getJdbcUrl("postgres", database));
    }

    @Autowired
    private BillScheduleService scheduleService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Long siteId;
    private String sn;

    @BeforeEach
    void createSiteAndMeter() {
        assertThat(jdbcTemplate.queryForObject("SELECT current_database()", String.class))
                .isEqualTo("billing_schedule_it");
        sn = "IT-SCHEDULE-" + UUID.randomUUID();
        siteId = jdbcTemplate.queryForObject(
                "INSERT INTO site(tenant_id,name,type) VALUES (1,?,'factory') RETURNING id", Long.class, sn);
        Long productId = jdbcTemplate.queryForObject(
                "INSERT INTO product_template(tenant_id,name,category) VALUES (1,?,'meter') RETURNING id",
                Long.class, sn);
        jdbcTemplate.update("""
                INSERT INTO device_instance(tenant_id,site_id,product_id,sn,name,protocol,status)
                VALUES (1,?,?,?,?,'mqtt','online')
                """, siteId, productId, sn, sn);
    }

    @Test
    void dailyScheduleGeneratesOnceThenSkipsExisting() {
        LocalDate yesterday = LocalDate.now().minusDays(1);
        Long schemeId = jdbcTemplate.queryForObject("""
                INSERT INTO tariff_scheme(tenant_id,site_id,name,mode,effective_date)
                VALUES (1,?,?,'tou',?) RETURNING id
                """, Long.class, siteId, sn, yesterday);
        jdbcTemplate.update("""
                INSERT INTO tariff_tou_period(scheme_id,period_type,start_time,end_time,price)
                VALUES (?,'flat','00:00','24:00',0.50)
                """, schemeId);
        // One-hour samples span both day boundaries, including the preceding baseline.
        jdbcTemplate.update("""
                INSERT INTO device_telemetry(time,device_sn,metric,value)
                SELECT CAST(? AS date) + h * interval '1 hour', ?, 'importKwh', 1000 + 10 * h
                FROM generate_series(-1,24) h
                """, yesterday, sn);

        scheduleService.generateDailyBills();

        assertThat(jobStatus("daily_bill", yesterday.toString())).containsExactly("success");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT kwh FROM bill_daily WHERE site_id = ? AND bill_date = ? AND status = 'active'
                """, BigDecimal.class, siteId, yesterday)).isEqualByComparingTo("240");

        scheduleService.generateDailyBills();

        assertThat(jobStatus("daily_bill", yesterday.toString())).containsExactly("success");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM bill_daily WHERE site_id = ? AND bill_date = ?", Integer.class, siteId, yesterday))
                .isEqualTo(1);
    }

    @Test
    void monthlyScheduleAggregatesLastMonth() {
        YearMonth lastMonth = YearMonth.now().minusMonths(1);
        jdbcTemplate.update("""
                INSERT INTO bill_daily(tenant_id,site_id,bill_date,kwh,energy_fee,meter_scope)
                SELECT 1, ?, CAST(? AS date) + day, 10, 5, json_build_array(CAST(? AS text))::text
                FROM generate_series(0, ?) day
                """, siteId, lastMonth.atDay(1), sn, lastMonth.lengthOfMonth() - 1);

        scheduleService.generateMonthlyBills();

        assertThat(jobStatus("monthly_bill", lastMonth.toString())).containsExactly("success");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT total_fee FROM bill_monthly WHERE site_id = ? AND bill_month = ?
                """, BigDecimal.class, siteId, lastMonth.toString()))
                .isEqualByComparingTo(BigDecimal.valueOf(5L * lastMonth.lengthOfMonth()));
    }

    private List<String> jobStatus(String jobType, String period) {
        return jdbcTemplate.queryForList("""
                SELECT status FROM billing_job WHERE job_type = ? AND site_id = ? AND period = ?
                """, String.class, jobType, siteId, period);
    }
}
