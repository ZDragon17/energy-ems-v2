package com.energy.common.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 启动期 API 模块规则覆盖校验（多租户收口 P0-2 的 fail-fast 机制）。
 *
 * <p>背景：ModuleAccessRules 是声明式规则表，此前"无规则命中 = 公共放行"（fail-open），
 * 新增接口一旦忘补规则即默认对所有租户公共可达，是隐蔽的越权面。本校验在启动时遍历
 * RequestMappingHandlerMapping 的全部 /api 端点，逐个断言 ModuleAccessRules.isCovered：
 * 未登记端点直接启动失败，把"忘补规则"从运行时静默放行变为构建期显式报错。</p>
 *
 * <p>路径规范化：Controller 映射里的路径模板变量（{id} 等）归一为 * 后匹配，
 * 与运行时实际请求形态等价（/api/devices/5 → /api/devices/*）。</p>
 */
@Component
public class ModuleCoverageValidator implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ModuleCoverageValidator.class);

    private final RequestMappingHandlerMapping handlerMapping;

    /**
     * @param handlerMapping 标准 MVC 端点映射；显式限定 Bean 名以避开 actuator 的
     *                       controllerEndpointHandlerMapping（同为 RequestMappingHandlerMapping 子类）
     */
    public ModuleCoverageValidator(
            @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
            RequestMappingHandlerMapping handlerMapping) {
        this.handlerMapping = handlerMapping;
    }

    @Override
    public void run(ApplicationArguments args) {
        Set<String> uncovered = new TreeSet<>();
        Map<RequestMappingInfo, HandlerMethod> handlerMethods = handlerMapping.getHandlerMethods();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : handlerMethods.entrySet()) {
            RequestMappingInfo info = e.getKey();
            HandlerMethod hm = e.getValue();
            String where = hm.getBeanType().getSimpleName() + "#" + hm.getMethod().getName();

            Set<String> patterns = patternsOf(info);
            Set<String> methods = methodsOf(info);
            for (String rawPath : patterns) {
                if (!rawPath.startsWith("/api/")) {
                    continue;
                }
                String path = normalize(rawPath);
                for (String method : methods) {
                    if (!ModuleAccessRules.isCovered(method, path)) {
                        uncovered.add(String.format("  %-6s %s   (%s)", method, path, where));
                    }
                }
            }
        }

        if (!uncovered.isEmpty()) {
            throw new IllegalStateException(
                    "以下 " + uncovered.size() + " 个 /api 端点未在 ModuleAccessRules 登记规则"
                            + "（fail-fast：新增接口必须显式归类，公共接口用 pub() 登记）：\n"
                            + String.join("\n", uncovered));
        }
        log.info("ModuleCoverageValidator: {} 个 /api 端点全部已归类（{} 个 handler 映射）",
                handlerMethods.size(), handlerMethods.size());
    }

    /** 兼容 Spring 6.0/6.1：优先 PathPatterns，退化到 Ant Patterns */
    private Set<String> patternsOf(RequestMappingInfo info) {
        Set<String> out = new TreeSet<>();
        if (info.getPathPatternsCondition() != null) {
            info.getPathPatternsCondition().getPatterns()
                    .forEach(p -> out.add(p.getPatternString()));
        } else if (info.getPatternsCondition() != null) {
            out.addAll(info.getPatternsCondition().getPatterns());
        }
        return out;
    }

    /** 无显式 methods（匹配所有方法）时按典型写+读方法全量校验 */
    private Set<String> methodsOf(RequestMappingInfo info) {
        Set<String> out = new TreeSet<>();
        if (info.getMethodsCondition() != null && !info.getMethodsCondition().getMethods().isEmpty()) {
            info.getMethodsCondition().getMethods()
                    .forEach(m -> out.add(m.name()));
        } else {
            out.addAll(List.of("GET", "POST", "PUT", "DELETE", "PATCH"));
        }
        return out;
    }

    /** {var} → *：规则表用 Ant 风格 */
    private String normalize(String path) {
        return path.replaceAll("\\{[^}]+\\}", "*");
    }
}
