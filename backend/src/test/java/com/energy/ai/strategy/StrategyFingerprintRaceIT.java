package com.energy.ai.strategy;

import com.energy.ai.strategy.mapper.StrategyEvaluationMapper;
import com.energy.integration.AbstractIT;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 双实例策略评估指纹去重（V88，TECH-DEBT 横向扩展批次残余 372 行收口）。
 *
 * <p>根因：应用层"查最近一次 → 判断指纹 → 插入"非原子，双实例首次评估各落一条。
 * 修复：input_fingerprint + 唯一索引 + insertIdempotent(ON CONFLICT DO NOTHING)，
 * 让 DB 成为最后防线。本 IT 用双线程 barrier 同时插同一 (strategy_id, fingerprint)，
 * 断言恰一条成功、表中恰一行——反证：撤掉唯一索引/改成普通 insert 则 2 条全成功而失败。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class StrategyFingerprintRaceIT extends AbstractIT {

    private static final long STRATEGY_ID = 9_601_001L;
    private static final String FINGERPRINT = "a".repeat(64);

    @Autowired
    private StrategyEvaluationMapper mapper;

    @BeforeEach
    @AfterEach
    void clean() {
        jdbcTemplate.update("DELETE FROM strategy_evaluation WHERE strategy_id = ?", STRATEGY_ID);
    }

    private StrategyEvaluation row(String fingerprint) {
        StrategyEvaluation e = new StrategyEvaluation();
        e.setStrategyId(STRATEGY_ID);
        e.setEvalWindowStart(LocalDate.of(2026, 11, 1));
        e.setEvalWindowEnd(LocalDate.of(2026, 11, 7));
        e.setBaselineArbitrage(new BigDecimal("100.00"));
        e.setStrategyArbitrage(new BigDecimal("120.00"));
        e.setSampleDays(7);
        e.setInputFingerprint(fingerprint);
        e.setDetailJson("{\"inputFingerprint\":\"" + fingerprint + "\"}");
        return e;
    }

    @Test
    void twoInstancesEvaluateSameInputOnlyOneRowLands() throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> a = pool.submit(() -> {
                barrier.await(30, TimeUnit.SECONDS);
                return mapper.insertIdempotent(row(FINGERPRINT));
            });
            Future<Integer> b = pool.submit(() -> {
                barrier.await(30, TimeUnit.SECONDS);
                return mapper.insertIdempotent(row(FINGERPRINT));
            });
            int ra = a.get(60, TimeUnit.SECONDS);
            int rb = b.get(60, TimeUnit.SECONDS);
            assertEquals(1, ra + rb, "双实例同指纹插入必须恰一条成功（ON CONFLICT DO NOTHING）");
        } finally {
            pool.shutdownNow();
        }
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM strategy_evaluation WHERE strategy_id = ? AND input_fingerprint = ?",
                Integer.class, STRATEGY_ID, FINGERPRINT);
        assertEquals(1, rows, "唯一索引必须保证同 (strategy_id, fingerprint) 仅一行");
    }

    @Test
    void differentFingerprintsBothLandAndNullFingerprintUnconstrained() throws Exception {
        // 不同指纹：两条都应落库（唯一索引不能误伤正常的历史评估序列）
        assertEquals(1, mapper.insertIdempotent(row("b".repeat(64))));
        assertEquals(1, mapper.insertIdempotent(row("c".repeat(64))));
        // 无指纹历史行（NULL 不进部分唯一索引）：同样输入可保留多行历史
        assertEquals(1, mapper.insertIdempotent(row(null)));
        assertEquals(1, mapper.insertIdempotent(row(null)));
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM strategy_evaluation WHERE strategy_id = ?", Integer.class, STRATEGY_ID);
        assertEquals(4, rows, "不同指纹 + NULL 指纹历史行都应保留");
    }
}
