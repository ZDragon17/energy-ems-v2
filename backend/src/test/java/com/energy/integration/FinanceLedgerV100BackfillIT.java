package com.energy.integration;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FinanceLedgerV100BackfillIT {

    @Test
    void upgradesLegacyVoucherNumbersAndEnforcesOneReversalPerLine() throws Exception {
        try (var pg = EmbeddedPostgres.builder().start()) {
            DataSource dataSource = pg.getPostgresDatabase();
            JdbcTemplate db = migrateTo99(dataSource);
            db.update("INSERT INTO gl_accounting_period(tenant_id, site_id, period) VALUES (1, 9861, '2026-08')");
            insertEntry(db, "GL-2026-08-000001", null);
            insertEntry(db, "GL-2026-08-000003", null);
            long original = insertEntry(db, "GL-2026-08-000005", null);
            insertEntry(db, "REV-EXISTING", original);

            Flyway upgrade = flyway(dataSource, "100");
            assertEquals(1, upgrade.migrate().migrationsExecuted);
            assertEquals("100", upgrade.info().current().getVersion().getVersion());
            assertEquals(5L, db.queryForObject("SELECT next_entry_seq FROM gl_accounting_period WHERE site_id = 9861", Long.class));
            assertEquals(4, db.queryForObject("SELECT count(*) FROM gl_entry WHERE site_id = 9861", Integer.class));
            assertThrows(org.springframework.dao.DuplicateKeyException.class,
                    () -> insertEntry(db, "REV-NEW", original));
        }
    }

    @Test
    void v100WaitsForConcurrentV99WritersBeforeBackfillingSequence() throws Exception {
        try (var pg = EmbeddedPostgres.builder().start()) {
            DataSource dataSource = pg.getPostgresDatabase();
            JdbcTemplate db = migrateTo99(dataSource);
            db.update("INSERT INTO gl_accounting_period(tenant_id, site_id, period) VALUES (1, 9861, '2026-08')");
            insertEntry(db, "GL-2026-08-000001", null);

            CountDownLatch writerStarted = new CountDownLatch(1);
            CountDownLatch releaseWriter = new CountDownLatch(1);
            AtomicReference<Throwable> writerFailure = new AtomicReference<>();
            Thread writer = new Thread(() -> {
                try (Connection connection = dataSource.getConnection()) {
                    connection.setAutoCommit(false);
                    try (Statement statement = connection.createStatement()) {
                        statement.execute("LOCK TABLE gl_entry IN ROW EXCLUSIVE MODE");
                        writerStarted.countDown();
                        if (!releaseWriter.await(20, java.util.concurrent.TimeUnit.SECONDS)) {
                            throw new AssertionError("writer release timed out");
                        }
                        statement.executeUpdate("""
                                INSERT INTO gl_entry(tenant_id, site_id, period, entry_no, line_no, entry_date,
                                    source_type, account_code, direction, amount, base_amount, algorithm_version)
                                VALUES (1, 9861, '2026-08', 'GL-2026-08-000009', 1, DATE '2026-08-10',
                                    'manual', 'V100-IT', 'debit', 100, 100, 'pre-V100-concurrent')
                                """);
                    }
                    connection.commit();
                } catch (Throwable e) {
                    writerFailure.set(e);
                    writerStarted.countDown();
                }
            });
            writer.start();
            assertTrue(writerStarted.await(20, java.util.concurrent.TimeUnit.SECONDS));

            AtomicReference<Throwable> migrationFailure = new AtomicReference<>();
            Thread migration = new Thread(() -> {
                try {
                    assertEquals(1, flyway(dataSource, "100").migrate().migrationsExecuted);
                } catch (Throwable e) {
                    migrationFailure.set(e);
                }
            });
            migration.start();
            Thread.sleep(300);
            assertEquals(0L, db.queryForObject(
                    "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public' "
                            + "AND table_name = 'gl_accounting_period' AND column_name = 'next_entry_seq'", Long.class));
            releaseWriter.countDown();
            writer.join(30_000);
            migration.join(30_000);
            assertNull(writerFailure.get());
            assertNull(migrationFailure.get());
            assertEquals(9L, db.queryForObject(
                    "SELECT next_entry_seq FROM gl_accounting_period WHERE site_id = 9861", Long.class));
        }
    }

    @Test
    void duplicateReversalsFailPreflightAndRollBackTheMigration() throws Exception {
        try (var pg = EmbeddedPostgres.builder().start()) {
            DataSource dataSource = pg.getPostgresDatabase();
            JdbcTemplate db = migrateTo99(dataSource);
            long original = insertEntry(db, "GL-2026-08-000001", null);
            insertEntry(db, "REV-OLD-A", original);
            insertEntry(db, "REV-OLD-B", original);

            Flyway upgrade = flyway(dataSource, "100");
            FlywayException failure = assertThrows(FlywayException.class, upgrade::migrate);
            assertTrue(failure.getMessage().contains("V100 preflight: duplicate ledger reversals"), failure::getMessage);
            assertTrue(failure.getMessage().contains("copies=2"), failure::getMessage);
            assertEquals("99", upgrade.info().current().getVersion().getVersion());
            assertEquals(2, db.queryForObject("SELECT count(*) FROM gl_entry WHERE reversal_of = ?", Integer.class, original));
            assertEquals(0, db.queryForObject("""
                    SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public'
                      AND table_name = 'gl_accounting_period' AND column_name = 'next_entry_seq'
                    """, Integer.class));
        }
    }

    private JdbcTemplate migrateTo99(DataSource dataSource) {
        Flyway baseline = flyway(dataSource, "99");
        baseline.migrate();
        assertEquals("99", baseline.info().current().getVersion().getVersion());
        return new JdbcTemplate(dataSource);
    }

    private Flyway flyway(DataSource dataSource, String target) {
        return Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .placeholders(Map.of("prodBaseline", "false")).target(target).load();
    }

    private long insertEntry(JdbcTemplate db, String entryNo, Long reversalOf) {
        return db.queryForObject("""
                INSERT INTO gl_entry(tenant_id, site_id, period, entry_no, line_no, entry_date,
                    source_type, account_code, direction, amount, base_amount, algorithm_version, reversal_of)
                VALUES (1, 9861, '2026-08', ?, 1, DATE '2026-08-10', 'manual', 'V100-IT', 'debit',
                    100, 100, 'pre-V100-count-rows', ?) RETURNING id
                """, Long.class, entryNo, reversalOf);
    }
}
