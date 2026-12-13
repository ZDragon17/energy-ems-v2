package com.energy.common.logdiag;

import com.energy.common.exception.BusinessException;
import com.energy.common.observability.logdiag.LogDiagDto;
import com.energy.common.observability.logdiag.LogDiagProperties;
import com.energy.common.observability.logdiag.LogDiagService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 验证诊断服务只认 Logback 的真实分隔符格式（与 logback-spring.xml 一致）。 */
class LogDiagRealLineFormatTest {

    @TempDir Path dir;

    @Test
    void parsesProductionLogbackFormat() throws Exception {
        // 真实格式：时间|级别|app=...|instance=...|pid=...|thread=...|traceId=...|runId=...|task=...|tenantId=...|userId=...|httpMethod=...|path=...|logger|msg
        String line = "2026-11-18T09:23:58.958+08:00|ERROR|app=energy-ems|instance=gragon|pid=17104|thread=main|traceId=real-1|runId=N/A|task=N/A|tenantId=N/A|userId=N/A|httpMethod=N/A|path=N/A|com.energy.alert.lf.NotifyNode|alert fired: ruleId=207 level=urgent";
        Files.writeString(dir.resolve("energy-ems-error.log"), line + "\n");
        LogDiagProperties props = new LogDiagProperties();
        props.setEnabled(true);
        props.setDirectory(dir);
        LogDiagService svc = new LogDiagService(props);
        LogDiagDto.Result result = svc.diagnose(new LogDiagDto.Query("real-1", null, null, "ERROR", null, null, null, 0));
        assertThat(result.entries()).hasSize(1);
        assertThat(result.entries().getFirst().traceId()).isEqualTo("real-1");
        assertThat(result.entries().getFirst().logger()).isEqualTo("com.energy.alert.lf.NotifyNode");
    }
}
