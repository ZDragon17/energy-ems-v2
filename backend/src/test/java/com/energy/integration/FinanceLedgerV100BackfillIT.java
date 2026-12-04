package com.energy.integration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 用旧版按行数取号生成的存量凭证检查 V100 升级后的连续过账。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class FinanceLedgerV100BackfillIT extends AccessITBase {

    private static final long SITE = 9861L;
    private static final String PERIOD = "2026-08";
    private static final String ACCOUNT = "V100-IT";
    private static final String LEGACY_ALGO = "pre-V100-count-rows";

    private static final ClassPathResource V100 = new ClassPathResource(
            "db/migration/V100__enterprise_concurrency_hardening.sql");

    private String token;

    @BeforeEach
    void setUp() {
        clean();
        jdbcTemplate.update("INSERT INTO site (id, tenant_id, name, type, status, deleted) "
                + "VALUES (?, 1, 'V100 回填站点', 'factory', 1, 0)", SITE);
        token = login("admin", "admin123");
        assertEquals(0, code(post("/api/enterprise/finance/accounts",
                Map.of("siteId", SITE, "code", ACCOUNT, "name", "回填科目", "accountType", "asset"), token)));
        assertEquals(0, code(post("/api/enterprise/finance/periods?siteId=" + SITE + "&period=" + PERIOD,
                Map.of(), token)));
        for (int voucher = 0; voucher < 3; voucher++) {
            insertLegacyEntry();
        }
        migrate();
    }

    @Test
    @DisplayName("V100 回填后连续过账 5 笔：全部成功且凭证号不与存量/彼此重复")
    void fivePostsAfterBackfillAllSucceedWithUniqueNumbers() {
        long backfilled = nextEntrySeq();
        for (int i = 1; i <= 5; i++) {
            ResponseEntity<Map> resp = post("/api/enterprise/finance/entries", posting(), token);
            assertEquals(0, code(resp), "第 " + i + " 笔过账应成功: " + resp.getBody());
        }

        assertEquals(5L, backfilled);
        assertEquals(10L, nextEntrySeq());
        assertEquals(List.of("GL-2026-08-000006", "GL-2026-08-000007", "GL-2026-08-000008",
                        "GL-2026-08-000009", "GL-2026-08-000010"),
                jdbcTemplate.queryForList("SELECT DISTINCT entry_no FROM gl_entry WHERE site_id = ? "
                        + "AND algorithm_version <> ? ORDER BY entry_no", String.class, SITE, LEGACY_ALGO));
    }

    @Test
    @DisplayName("回填幂等且自愈：已在偏低值（旧 COUNT 回填）上重跑会抬到旧最大号，重复执行不再变化")
    void backfillIsIdempotentAndSelfHeals() {
        // 模拟已执行过旧回填（COUNT 口径 → 3）的库
        jdbcTemplate.update("UPDATE gl_accounting_period SET next_entry_seq = 3 WHERE site_id = ?", SITE);
        migrate();
        assertEquals(5L, nextEntrySeq(), "重跑新回填应把偏低序号抬到旧最大号");

        migrate();
        assertEquals(5L, nextEntrySeq(), "重复执行结果一致");

        jdbcTemplate.update("UPDATE gl_accounting_period SET next_entry_seq = 6 WHERE site_id = ?", SITE);
        migrate();
        assertEquals(6L, nextEntrySeq(), "回填不能回退已推进的序号");
    }

    private long nextEntrySeq() {
        return jdbcTemplate.queryForObject("SELECT next_entry_seq FROM gl_accounting_period WHERE site_id = ?",
                Long.class, SITE);
    }

    private Map<String, Object> posting() {
        List<Map<String, Object>> lines = List.of(
                Map.of("accountCode", ACCOUNT, "direction", "debit", "amount", 100),
                Map.of("accountCode", ACCOUNT, "direction", "credit", "amount", 100));
        return Map.of("siteId", SITE, "period", PERIOD, "entryDate", "2026-08-20",
                "sourceType", "manual", "lines", lines);
    }

    private void insertLegacyEntry() {
        long seq = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM gl_entry WHERE site_id = ? AND period = ?",
                Long.class, SITE, PERIOD) + 1;
        String no = "GL-" + PERIOD + "-" + String.format("%06d", seq);
        for (String dir : List.of("debit", "credit")) {
            jdbcTemplate.update("INSERT INTO gl_entry(tenant_id, site_id, period, entry_no, line_no, entry_date, "
                    + "source_type, account_code, direction, amount, tax_amount, currency, fx_rate, base_amount, "
                    + "status, algorithm_version) VALUES (1, ?, ?, ?, ?, DATE '2026-08-10', 'manual', ?, ?, 100, 0, "
                    + "'CNY', 1, 100, 'posted', ?)",
                    SITE, PERIOD, no, "debit".equals(dir) ? 1 : 2, ACCOUNT, dir, LEGACY_ALGO);
        }
    }

    private void migrate() {
        new ResourceDatabasePopulator(V100).execute(jdbcTemplate.getDataSource());
    }

    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM gl_entry WHERE site_id = ?", SITE);
        jdbcTemplate.update("DELETE FROM gl_accounting_period WHERE site_id = ?", SITE);
        jdbcTemplate.update("DELETE FROM gl_account WHERE tenant_id = 1 AND code = ?", ACCOUNT);
        jdbcTemplate.update("DELETE FROM site WHERE id = ?", SITE);
    }
}
