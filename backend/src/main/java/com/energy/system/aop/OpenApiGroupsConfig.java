package com.energy.system.aop;

import org.springdoc.core.customizers.OperationCustomizer;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 接口文档按功能分组（Knife4j 左上角下拉切换），按路径前缀归类；新增前缀须补到对应组，
 * 否则只能在「全部」组里看到。springdoc 的全局 OperationCustomizer 不作用于分组，须显式挂到每组。
 */
@Configuration
public class OpenApiGroupsConfig {

    private final OperationCustomizer javadocCustomizer;

    public OpenApiGroupsConfig(@Qualifier("javadocOperationCustomizer") OperationCustomizer javadocCustomizer) {
        this.javadocCustomizer = javadocCustomizer;
    }

    @Bean
    public GroupedOpenApi allGroup() {
        return group("00-all", "全部", "/api/**");
    }

    @Bean
    public GroupedOpenApi platformGroup() {
        return group("01-platform", "平台与租户", "/api/tenants/**", "/api/platform/**", "/api/licenses/**", "/api/white-label/**");
    }

    @Bean
    public GroupedOpenApi systemGroup() {
        return group("02-system", "系统与权限", "/api/auth/**", "/api/system/**", "/api/org/**", "/api/operation-logs/**", "/api/users/**");
    }

    @Bean
    public GroupedOpenApi assetGroup() {
        return group("03-asset", "站点与设备", "/api/sites/**", "/api/devices/**", "/api/device-auth/**", "/api/oneline/**", "/api/realtime/**");
    }

    @Bean
    public GroupedOpenApi billingGroup() {
        return group("04-billing", "电价与计费", "/api/tariff/**", "/api/billing/**", "/api/demand/**");
    }

    @Bean
    public GroupedOpenApi alertGroup() {
        return group("05-alert", "告警中心", "/api/alert/**");
    }

    @Bean
    public GroupedOpenApi analyticsGroup() {
        return group("06-analytics", "分析与报表", "/api/dashboard/**", "/api/dashboards/**", "/api/reports/**",
                "/api/carbon/**", "/api/computed-points/**", "/api/revenue/**");
    }

    @Bean
    public GroupedOpenApi evcsGroup() {
        return group("07-evcs", "充电桩", "/api/evcs/**");
    }

    @Bean
    public GroupedOpenApi vppGroup() {
        return group("08-vpp", "虚拟电厂", "/api/vpp/**");
    }

    @Bean
    public GroupedOpenApi opsGroup() {
        return group("09-ops", "工单与AI", "/api/work-orders/**", "/api/ai/**");
    }

    private GroupedOpenApi group(String name, String displayName, String... paths) {
        return GroupedOpenApi.builder().group(name).displayName(displayName).pathsToMatch(paths)
                .addOperationCustomizer(javadocCustomizer).build();
    }
}
