package com.energy.arch;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.4 计量完整性不变量守卫（源码级，防止 Phase 1 修复被无声回退）。
 *
 * <p>十维度走查的核心结论是"系统声称可溯源却静默丢帧"。Phase 1 用三处改动消除该断裂：
 * ①offer 三态返回、②遥测 INSERT 幂等、③丢弃进封账守卫。这三条若被后续重构无意删除，
 * 单测/IT 未必能立刻发现（尤其并发与跨进程场景）。本测试把三条不变量固化为源码断言，
 * 让"回退修复"在测试阶段直接失败——即走查结论变成唯一真相源，而非注释。</p>
 */
class MeteringInvariantGuardTest {

    private static final String BACKEND = "src/main/java/com/energy/";

    private String src(String rel) throws IOException {
        return Files.readString(Path.of(BACKEND + rel));
    }

    @Test
    @DisplayName("不变量①：TelemetryBuffer 必须提供三态 offerWithStatus（丢弃不可对上游隐瞒）")
    void offerStatusMustExist() throws IOException {
        String code = src("device/service/TelemetryBuffer.java");
        assertTrue(code.contains("enum OfferResult"), "OfferResult 三态枚举不得被删除");
        assertTrue(code.contains("DROPPED_QUEUE_FULL"), "队列满丢弃状态不得被删除");
        assertTrue(code.contains("offerWithStatus"), "三态入队方法不得被删除");
    }

    @Test
    @DisplayName("不变量②：遥测 INSERT 必须带 ON CONFLICT DO NOTHING（507 重试幂等）")
    void telemetryInsertMustBeIdempotent() throws IOException {
        String code = src("device/service/TelemetryBuffer.java");
        assertTrue(code.contains("ON CONFLICT (device_sn, metric, time, value) DO NOTHING"),
                "遥测落库必须保留幂等 UPSERT，否则重发会双倍计费");
        assertTrue(code.contains("uk_telemetry_frame") || code.contains("ON CONFLICT"),
                "必须显式声明幂等冲突目标");
    }

    @Test
    @DisplayName("不变量③：封账必须检查 telemetry_drop_log（丢弃账期拒封）")
    void closeMustCheckDropLog() throws IOException {
        String code = src("billing/engine/BillingPeriodService.java");
        assertTrue(code.contains("telemetry_drop_log"),
                "lockMonth 必须查询丢弃日志，否则计量不完整账期可被封账");
        assertTrue(code.contains("计量数据不完整"),
                "封账拒绝必须给出明确原因（计量不完整）");
    }

    @Test
    @DisplayName("不变量④：V86/V87 迁移必须存在（幂等索引 + 丢弃日志表）")
    void migrationsMustExist() {
        Path v86 = Path.of("src/main/resources/db/migration/V86__telemetry_ingest_idempotency.sql");
        Path v87 = Path.of("src/main/resources/db/migration/V87__telemetry_drop_log.sql");
        assertTrue(Files.exists(v86), "V86 幂等索引迁移不得被删除");
        assertTrue(Files.exists(v87), "V87 丢弃日志迁移不得被删除");
    }
}
