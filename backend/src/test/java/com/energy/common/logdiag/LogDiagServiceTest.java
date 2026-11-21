package com.energy.common.logdiag;

import com.energy.common.exception.BusinessException;
import com.energy.common.observability.logdiag.LogDiagDto;
import com.energy.common.observability.logdiag.LogDiagProperties;
import com.energy.common.observability.logdiag.LogDiagService;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LogDiagServiceTest {
    private static final String LINE1 = "2026-11-18T09:22:21.482+08:00|INFO |app=energy-ems|instance=i1|pid=1|thread=http-1|traceId=aaa|runId=N/A|task=N/A|tenantId=1|userId=1|httpMethod=POST|path=/api/auth/login|c.e.s.AuthService|event=auth.login.succeeded tenantId=1 userId=1";
    private static final String LINE2 = "2026-11-18T09:23:00.000+08:00|ERROR|app=energy-ems|instance=i1|pid=1|thread=http-2|traceId=bbb|runId=run-1|task=billing.schedule|tenantId=N/A|userId=N/A|httpMethod=N/A|path=N/A|c.e.b.BillScheduleService|event=billing.schedule.query.failed\njava.lang.IllegalStateException: billing failed\n\tat com.energy.billing.Foo.bar(Foo.java:42)\nCaused by: java.sql.SQLTransientConnectionException: Connection refused\n\tat com.zaxxer.hikari.pool.HikariPool.getConnection(HikariPool.java:191)";
    private static final LogDiagDto.Query ALL = new LogDiagDto.Query(null, null, null, null, null, null, null, 0);
    @TempDir Path dir;

    private LogDiagProperties properties() {
        LogDiagProperties props = new LogDiagProperties();
        props.setEnabled(true);
        props.setDirectory(dir);
        return props;
    }

    private LogDiagService service(boolean enabled) throws Exception {
        // 实际 Logback 配置会把 ERROR 同时写到主日志和 ERROR 文件。
        Files.writeString(dir.resolve("energy-ems.log"), LINE1 + "\n" + LINE2 + "\n");
        Files.writeString(dir.resolve("energy-ems-error.log"), LINE2 + "\n");
        Files.writeString(dir.resolve("secret.txt"), "password=should-not-appear\n");
        LogDiagProperties props = properties();
        props.setEnabled(enabled);
        return new LogDiagService(props);
    }

    @Test
    void disabledByDefault() throws Exception {
        // 配置类默认值直测：未显式开启时 enabled 必须为 false（防后续重构把默认翻转成 true）
        assertThat(new LogDiagProperties().isEnabled()).isFalse();
        assertThatThrownBy(() -> service(false).diagnose(ALL)).isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(503);
    }

    @Test
    void filtersAndDoesNotCountErrorCopyTwice() throws Exception {
        LogDiagService svc = service(true);
        LogDiagDto.Result all = svc.diagnose(ALL);
        assertThat(all.entries()).hasSize(2);
        assertThat(all.filesScanned()).isEqualTo(1);
        assertThat(all.summary()).containsEntry("matchedEntries", 2L).containsEntry("errorEvents", 1L);
        assertThat(all.topErrors()).filteredOn(c -> c.key().equals("event=billing.schedule.query.failed"))
                .singleElement().extracting(LogDiagDto.Counter::count).isEqualTo(1);
        assertThat(all.findings()).extracting(LogDiagDto.Finding::title).contains("计费任务查询失败");
        LogDiagDto.Result filtered = svc.diagnose(new LogDiagDto.Query("bbb", "run-1", "billing.schedule", "ERROR", null, null, null, 0));
        assertThat(filtered.entries()).singleElement().extracting(LogDiagDto.Entry::traceId).isEqualTo("bbb");
        assertThat(filtered.summary().get("traceIdFilter")).isEqualTo(true);
    }

    @Test
    void attachesRealMultilineCauseAndProjectLocation() throws Exception {
        LogDiagDto.Result result = service(true).diagnose(new LogDiagDto.Query("bbb", null, null, null, "Connection refused", null, null, 0));
        LogDiagDto.ExceptionDetail exception = result.entries().getFirst().exception();
        assertThat(exception.type()).isEqualTo("java.lang.IllegalStateException");
        assertThat(exception.rootCauseType()).isEqualTo("java.sql.SQLTransientConnectionException");
        assertThat(exception.location()).isEqualTo("com.energy.billing.Foo.bar(Foo.java:42)");
        assertThat(exception.stackTrace()).hasSize(4).anyMatch(s -> s.contains("Connection refused"));
        assertThat(exception.truncated()).isFalse();
        assertThat(result.topErrors()).extracting(LogDiagDto.Counter::key)
                .contains("throwable=java.lang.IllegalStateException", "throwable=java.sql.SQLTransientConnectionException");
    }

    @Test
    void filtersByLevelTimeAndReturnsAccurateTotalDespiteLimit() throws Exception {
        LogDiagService svc = service(true);
        assertThat(svc.diagnose(new LogDiagDto.Query(null, null, null, "ERROR", null, null, null, 0)).entries()).hasSize(1);
        assertThat(svc.diagnose(new LogDiagDto.Query(null, null, null, null, "query.failed", null, null, 0)).entries()).hasSize(1);
        assertThat(svc.diagnose(new LogDiagDto.Query(null, null, null, null, null, "2026-11-18T09:23:00+08:00", "2026-11-18T10:00:00+08:00", 0)).entries()).hasSize(1);
        LogDiagDto.Result limited = svc.diagnose(new LogDiagDto.Query(null, null, null, null, null, null, null, 1));
        assertThat(limited.entries()).hasSize(1);
        assertThat(limited.summary()).containsEntry("matchedEntries", 2L).containsEntry("returnedEntries", 1);
        assertThat(limited.truncated()).isTrue();
    }

    @Test
    void validatesTimeWindowLevelAndLimit() throws Exception {
        LogDiagService svc = service(true);
        List<LogDiagDto.Query> invalid = List.of(
                new LogDiagDto.Query(null, null, null, null, null, "yesterday", null, 0),
                new LogDiagDto.Query(null, null, null, null, null, "2026-11-19T00:00:00Z", "2026-11-18T00:00:00Z", 0),
                new LogDiagDto.Query(null, null, null, "fatal", null, null, null, 0),
                new LogDiagDto.Query(null, null, null, null, null, null, null, -1));
        invalid.forEach(query -> assertThatThrownBy(() -> svc.diagnose(query)).isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400));
    }

    @Test
    void malformedLogTimeDoesNotBecomeBadRequest() throws Exception {
        Files.writeString(dir.resolve("energy-ems.log"), LINE1.replace("2026-11-18T", "2026-99-18T") + "\n" + LINE1 + "\n");
        LogDiagDto.Result result = new LogDiagService(properties()).diagnose(ALL);
        assertThat(result.entries()).hasSize(1);
        assertThat(result.summary()).containsEntry("malformedHeaders", 1L);
        assertThat(result.warnings()).anyMatch(s -> s.contains("损坏"));
    }

    @Test
    void scanByteBudgetIsSharedAcrossFilesAndUsesUtf8() throws Exception {
        String line = LINE1 + "中文".repeat(70) + "\n";
        Files.writeString(dir.resolve("energy-ems.log"), line);
        Files.writeString(dir.resolve("energy-ems.2026-11-17.0.log"), line);
        LogDiagProperties props = properties();
        props.setMaxScanBytes(1024);
        LogDiagDto.Result result = new LogDiagService(props).diagnose(ALL);
        assertThat(result.filesScanned()).isEqualTo(2);
        assertThat(result.summary()).containsEntry("bytesScanned", 1024L);
        assertThat(result.truncated()).isTrue();
        assertThat(result.warnings()).anyMatch(s -> s.contains("总字节上限"));
    }

    @Test
    void longLineAndStackAreBoundedAndReported() throws Exception {
        Files.writeString(dir.resolve("energy-ems.log"), LINE1 + "中".repeat(20_000) + "\n" + LINE2 + "\n"
                + "\tat com.energy.X.a(X.java:1)\n".repeat(100));
        LogDiagProperties props = properties();
        props.setMaxLineChars(400);
        LogDiagDto.Result result = new LogDiagService(props).diagnose(ALL);
        assertThat(result.entries()).hasSize(2);
        assertThat(result.entries().getFirst().message().length()).isLessThanOrEqualTo(400);
        LogDiagDto.ExceptionDetail exception = result.entries().get(1).exception();
        assertThat(exception.stackTrace()).hasSize(40);
        assertThat(exception.stackTrace().stream().mapToInt(String::length).sum()).isLessThanOrEqualTo(8000);
        assertThat(exception.truncated()).isTrue();
        assertThat(result.warnings()).anyMatch(s -> s.contains("超长日志行"));
    }

    @Test
    void lineBudgetIncludesStackLines() throws Exception {
        service(true);
        LogDiagProperties props = properties();
        props.setMaxLines(3);
        LogDiagDto.Result result = new LogDiagService(props).diagnose(ALL);
        assertThat(result.linesScanned()).isEqualTo(3);
        assertThat(result.truncated()).isTrue();
        assertThat(result.warnings()).anyMatch(s -> s.contains("总行数上限"));
    }

    @Test
    void fallsBackToErrorFileWhenMainIsAbsent() throws Exception {
        Files.writeString(dir.resolve("energy-ems-error.log"), LINE2 + "\n");
        LogDiagDto.Result result = new LogDiagService(properties()).diagnose(ALL);
        assertThat(result.filesScanned()).isEqualTo(1);
        assertThat(result.entries()).singleElement().extracting(LogDiagDto.Entry::level).isEqualTo("ERROR");
    }

    @Test
    void matchesGlobOnlyByFileName() {
        assertThat(LogDiagService.matchesGlob("energy-ems.log", "energy-ems.log")).isTrue();
        assertThat(LogDiagService.matchesGlob("energy-ems.2026-11-18.0.log", "energy-ems.*.log")).isTrue();
        assertThat(LogDiagService.matchesGlob("secret.txt", "energy-ems.*.log")).isFalse();
        assertThat(LogDiagService.matchesGlob("../../etc/passwd", "energy-ems.log")).isFalse();
    }

    @Test
    void rejectsSymlinkEscapingLogDirectory() throws Exception {
        Path outside = dir.getParent().resolve("logdiag-outside-" + System.nanoTime() + ".log");
        Files.writeString(outside, LINE1.replace("auth.login.succeeded", "outside_secret_event") + "\n");
        try {
            try { Files.createSymbolicLink(dir.resolve("energy-ems.linked.log"), outside); }
            catch (UnsupportedOperationException | SecurityException | IOException e) {
                Assumptions.assumeTrue(false, "当前平台/账户不能创建符号链接：" + e.getClass().getSimpleName());
            }
            LogDiagDto.Result result = new LogDiagService(properties()).diagnose(ALL);
            // 检查实际内容，不能用链接名检查；toRealPath 后的文件名可能改变。
            assertThat(result.entries()).noneMatch(e -> e.message().contains("outside_secret_event"));
            assertThat(result.filesScanned()).isZero();
        } finally { Files.deleteIfExists(outside); }
    }

    @Test
    void distinctAggregationKeysAreCappedWithExactCapacityAndDropCount() throws Exception {
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 10_050; i++) many.append(LINE1.replace("event=auth.login.succeeded", "event=k" + i)).append('\n');
        many.append(LINE1.replace("event=auth.login.succeeded", "event=k0")).append('\n');
        Files.writeString(dir.resolve("energy-ems.log"), many.toString());
        LogDiagDto.Result result = new LogDiagService(properties()).diagnose(ALL);
        assertThat(result.summary()).containsEntry("events", 10_000).containsEntry("droppedAggregationKeys", 50L)
                .containsEntry("matchedEntries", 10_051L);
        assertThat(result.topErrors()).filteredOn(c -> c.key().equals("event=k0")).singleElement()
                .extracting(LogDiagDto.Counter::count).isEqualTo(2);
        assertThat(result.warnings()).anyMatch(w -> w.contains("聚合 key 达到上限"));
    }

    @Test
    void summaryKeepsLowFrequencyPlaybookEventBeyondTop20() throws Exception {
        // 25 个各出现 2 次的噪音事件挤满 top20；仅 1 次的 PLAYBOOK 低频事件不得被淹没。
        StringBuilder noise = new StringBuilder();
        for (int i = 0; i < 25; i++) {
            String line = LINE1.replace("event=auth.login.succeeded", "event=noise" + i) + "\n";
            noise.append(line).append(line);
        }
        noise.append(LINE1.replace("event=auth.login.succeeded", "event=audit.write.dropped")).append('\n');
        Files.writeString(dir.resolve("energy-ems.log"), noise.toString());
        LogDiagService svc = new LogDiagService(properties());
        LogDiagDto.Result result = svc.diagnose(ALL);
        assertThat(result.topErrors()).hasSize(21)
                .filteredOn(c -> c.key().equals("event=audit.write.dropped"))
                .singleElement().extracting(LogDiagDto.Counter::count).isEqualTo(1);
        assertThat(svc.renderSummary(result)).contains("审计队列丢弃");
    }

    @Test
    void diagnosesClusterListenerAndOutboxFailuresWithStaticGuidance() throws Exception {
        Files.writeString(dir.resolve("energy-ems.log"),
                LINE1.replace("auth.login.succeeded", "cluster.signal.listener.failed") + " runtime-detail-canary\n"
                        + LINE1.replace("auth.login.succeeded", "workorder.outbox.send.failed") + "\n");
        LogDiagService svc = new LogDiagService(properties());
        LogDiagDto.Result result = svc.diagnose(ALL);
        assertThat(result.findings()).extracting(LogDiagDto.Finding::title)
                .contains("集群信号本地监听器异常", "工单 outbox 投递失败");
        assertThat(svc.renderSummary(result)).contains("集群信号本地监听器异常", "工单 outbox 投递失败")
                .doesNotContain("runtime-detail-canary");
    }

    @Test
    void renderSummaryDoesNotLeakDynamicFieldsOrRawEvidence() throws Exception {
        service(true);
        Files.writeString(dir.resolve("energy-ems.log"), LINE1.replace("aaa", "secret_canary")
                .replace("c.e.s.AuthService", "secret_canary")
                .replace("auth.login.succeeded", "secret_canary") + " password=secret_canary\n" + LINE2 + "\n");
        LogDiagService svc = new LogDiagService(properties());
        String summary = svc.renderSummary(svc.diagnose(ALL));
        assertThat(summary).contains("日志诊断摘要", "计费任务查询失败");
        assertThat(summary).doesNotContain("secret_canary", "password", "Connection refused", "Foo.java", "java.sql");
    }
}
