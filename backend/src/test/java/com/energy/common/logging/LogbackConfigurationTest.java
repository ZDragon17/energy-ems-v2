package com.energy.common.logging;

import ch.qos.logback.classic.LoggerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.core.env.StandardEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 在独立 JVM 加载真实 Spring Logback 配置，避免污染其他测试的全局 LoggerContext。 */
public class LogbackConfigurationTest {
    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    @TempDir
    Path directory;

    @Test
    void productionLogsAreWrittenToConfiguredDirectoryWithFullContextAndStack() throws Exception {
        Path output = directory.resolve("console.log");
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-cp", System.getProperty("java.class.path"), Probe.class.getName(), directory.toString())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(25, TimeUnit.SECONDS), "Logback probe must terminate");
            assertEquals(0, process.exitValue(), () -> read(output));
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
        String main = Files.readString(directory.resolve("energy-ems.log"));
        String errors = Files.readString(directory.resolve("energy-ems-error.log"));
        String console = Files.readString(output);
        assertTrue(main.contains("event=probe.info"));
        assertFalse(errors.contains("event=probe.info"), "error file must exclude INFO");
        for (String text : new String[]{main, errors, console}) {
            assertTrue(text.contains("event=probe.failed"));
            assertTrue(text.contains("traceId=" + TRACE_ID));
            assertTrue(text.contains("tenantId=42|userId=7|httpMethod=POST|path=/api/probe"));
            assertTrue(text.contains("java.lang.IllegalStateException: diagnostic sentinel"));
            assertTrue(text.contains("Caused by: java.io.IOException: dependency sentinel"));
            assertTrue(text.contains("LogbackConfigurationTest$Probe.main"), "stack frames must remain");
        }
    }

    private static String read(Path path) {
        try { return Files.readString(path); }
        catch (Exception e) { return e.toString(); }
    }

    /** 子进程入口，不启动 Web/数据库/Redis。 */
    public static class Probe {
        public static void main(String[] args) {
            System.setProperty("LOG_PATH", args[0]);
            StandardEnvironment environment = new StandardEnvironment();
            environment.setActiveProfiles("prod");
            LoggingSystem logging = LoggingSystem.get(Probe.class.getClassLoader());
            logging.beforeInitialize();
            logging.initialize(new LoggingInitializationContext(environment), "classpath:logback-spring.xml", null);
            MDC.put("traceId", TRACE_ID);
            MDC.put("tenantId", "42");
            MDC.put("userId", "7");
            MDC.put("httpMethod", "POST");
            MDC.put("path", "/api/probe");
            var logger = LoggerFactory.getLogger(Probe.class);
            logger.info("event=probe.info");
            logger.error("event=probe.failed", new IllegalStateException("diagnostic sentinel",
                    new java.io.IOException("dependency sentinel")));
            MDC.clear();
            ((LoggerContext) LoggerFactory.getILoggerFactory()).stop();
        }
    }
}
