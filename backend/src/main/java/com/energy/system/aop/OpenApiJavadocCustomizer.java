package com.energy.system.aop;

import com.github.therapi.runtimejavadoc.ClassJavadoc;
import com.github.therapi.runtimejavadoc.CommentFormatter;
import com.github.therapi.runtimejavadoc.MethodJavadoc;
import com.github.therapi.runtimejavadoc.RuntimeJavadoc;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.tags.Tag;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * 接口文档自动补全：用 Javadoc 首句作为分组名（类）与接口摘要（方法），
 * 替代默认的 system-menu-controller / update_6。显式写了 @Tag/@Operation 的接口不受影响。
 */
@Configuration
public class OpenApiJavadocCustomizer {

    private static final Pattern FIRST_SENTENCE_END = Pattern.compile("[：:（(。；;，,\\n]");
    private static final CommentFormatter FORMATTER = new CommentFormatter();

    @Bean
    public OperationCustomizer javadocOperationCustomizer() {
        return (Operation operation, HandlerMethod handlerMethod) -> {
            // springdoc 检测到 therapi 后会把整段 Javadoc 塞进 summary，这里收敛为首句；显式 @Operation(summary) 优先
            var annotation = handlerMethod.getMethodAnnotation(io.swagger.v3.oas.annotations.Operation.class);
            if (annotation == null || annotation.summary().isEmpty()) {
                MethodJavadoc method = RuntimeJavadoc.getJavadoc(handlerMethod.getMethod());
                String summary = firstSentence(FORMATTER.format(method.getComment()));
                OpLog opLog = handlerMethod.getMethodAnnotation(OpLog.class);
                if (summary.isEmpty() && opLog != null) {
                    summary = opLog.action();
                }
                if (!summary.isEmpty()) {
                    operation.setSummary(summary);
                }
            }
            if (!hasExplicitTag(handlerMethod)) {
                ClassJavadoc cls = RuntimeJavadoc.getJavadoc(handlerMethod.getBeanType());
                String tag = firstSentence(FORMATTER.format(cls.getComment()));
                if (!tag.isEmpty()) {
                    operation.setTags(List.of(tag));
                }
            }
            return operation;
        };
    }

    /** Knife4j 侧栏按根节点 tags 生成：把 springdoc 按类名生成的旧英文 tag 换成接口上实际用到的中文 tag。 */
    @Bean
    public GlobalOpenApiCustomizer javadocRootTagsCustomizer() {
        return openApi -> {
            Set<String> used = new TreeSet<>();
            openApi.getPaths().values().forEach(item -> item.readOperations()
                    .forEach(op -> used.addAll(op.getTags() == null ? List.of() : op.getTags())));
            openApi.setTags(used.stream().map(name -> new Tag().name(name)).toList());
        };
    }

    static String methodSummary(java.lang.reflect.Method method) {
        return firstSentence(FORMATTER.format(RuntimeJavadoc.getJavadoc(method).getComment()));
    }

    static String classSummary(Class<?> type) {
        return firstSentence(FORMATTER.format(RuntimeJavadoc.getJavadoc(type).getComment()));
    }

    private static boolean hasExplicitTag(HandlerMethod handlerMethod) {
        return handlerMethod.getBeanType().isAnnotationPresent(io.swagger.v3.oas.annotations.tags.Tag.class);
    }

    private static String firstSentence(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.strip();
        var matcher = FIRST_SENTENCE_END.matcher(trimmed);
        return (matcher.find() ? trimmed.substring(0, matcher.start()) : trimmed).strip();
    }
}
