package com.energy.common.observability;

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.OtlpTracingAutoConfiguration;
import org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.StandardEnvironment;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * OTLP 导出走 Boot 标准装配：加载真实 application.yml / application-dev.yml，只起追踪相关自动配置。
 * 不配 endpoint 不建 exporter（追踪上下文照常）；配置 endpoint 后就推送；
 * 写成「已设置但为空」上下文起不来——yml 不能写 {@code endpoint: ${X:}}。
 *
 * <p>不用 @SpringBootTest：第二个完整应用上下文会改写 Sa-Token 的全局静态（SaManager 持有 StpInterface），
 * 同 JVM 后续集成测试的鉴权会落到这个上下文的 bean 上，它被关闭时连锁 500；它的定时任务与导出器
 * 也会在本测试结束后继续运行。</p>
 *
 * <p>覆盖边界：SdkTracerProvider → OtlpHttpSpanExporter → HTTP 这条导出链；Micrometer 桥接（响应头/日志
 * traceId）由运行时复验覆盖。若改用 gRPC 传输，exporter 类型断言需同步调整。</p>
 */
class OtlpTracingExportTest {

    /**
     * 隔离系统环境变量与系统属性：构建机若恰好
     * 导出该变量（或 SPRING_PROFILES_ACTIVE），「不配 endpoint」的结论会随机器漂移。只保留 application.yml
     * （其中 spring.profiles.active=dev 带出 application-dev.yml）与用例内联属性。
     * SDK、Tracing 和 OTLP 自动配置负责资源、TracerProvider 与 HTTP exporter。
     */
    private final ApplicationContextRunner runner = new ApplicationContextRunner(() -> {
                AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
                StandardEnvironment environment = new StandardEnvironment();
                environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                context.setEnvironment(environment);
                return context;
            })
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(
                    OpenTelemetrySdkAutoConfiguration.class,
                    OpenTelemetryTracingAutoConfiguration.class,
                    OtlpTracingAutoConfiguration.class));

    private HttpServer collector;

    @AfterEach
    void stopCollector() {
        if (collector != null) {
            collector.stop(0);
        }
    }

    @Test
    void 不配endpoint时不建exporter_追踪上下文照常() {
        runner.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            // 前提：生效的是真实的 application.yml + application-dev.yml（dev 库地址只在后者里定义）
            assertThat(ctx.getEnvironment().getActiveProfiles()).containsExactly("dev");
            assertThat(ctx.getEnvironment().getProperty("spring.datasource.url")).startsWith("jdbc:postgresql:");
            assertThat(ctx).hasSingleBean(SdkTracerProvider.class);
            assertThat(ctx).doesNotHaveBean(OtlpHttpSpanExporter.class);
        });
    }

    @Test
    void 配置endpoint后向collector推送span() throws IOException {
        List<String> received = new CopyOnWriteArrayList<>();
        collector = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        collector.createContext("/v1/traces", exchange -> {
            exchange.getRequestBody().readAllBytes();
            received.add(String.valueOf(exchange.getRequestHeaders().getFirst("Content-Type")));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        collector.start();

        runner.withPropertyValues(
                        "management.opentelemetry.tracing.export.otlp.endpoint=http://127.0.0.1:" + collector.getAddress().getPort()
                                + "/v1/traces",
                        "management.tracing.sampling.probability=1.0")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(OtlpHttpSpanExporter.class);
                    SdkTracerProvider tracerProvider = ctx.getBean(SdkTracerProvider.class);
                    tracerProvider.get("otlp-probe").spanBuilder("probe").startSpan().end();
                    assertThat(tracerProvider.forceFlush().join(10, TimeUnit.SECONDS).isSuccess()).isTrue();
                    assertThat(received).isNotEmpty();
                    assertThat(received.get(0)).contains("protobuf");
                });
    }

    @Test
    void endpoint已设置但为空时上下文启动失败() {
        runner.withPropertyValues("management.opentelemetry.tracing.export.otlp.endpoint=")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    // 根因须是 exporter 拒收空地址，而不是其他装配问题（文案来自 OpenTelemetry 导出器构建器，升级后需复核）
                    assertThat(ctx.getStartupFailure()).rootCause().hasMessageContaining("endpoint");
                });
    }
}
