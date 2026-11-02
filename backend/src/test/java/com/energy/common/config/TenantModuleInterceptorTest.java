package com.energy.common.config;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 模块拦截器与规则表：未开通模块拒绝、共用接口任一模块放行、公共接口不校验、旧会话 fail-closed。
 */
class TenantModuleInterceptorTest {

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    private static boolean call(Set<String> enabled, String method, String uri) {
        TenantContext.setTenantId(7L);
        TenantModuleInterceptor it = new TenantModuleInterceptor(tenantId -> enabled);
        return it.preHandle(new MockHttpServletRequest(method, uri), new MockHttpServletResponse(), new Object());
    }

    @Test
    void 未开通模块的专属接口返回403业务异常() {
        assertThatThrownBy(() -> call(Set.of("dashboard", "storage"), "GET", "/api/vpp/signings"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("当前租户未开通该功能模块")
                .extracting("code").isEqualTo(403);
    }

    @Test
    void 已开通模块放行() {
        assertThat(call(Set.of("vpp"), "POST", "/api/vpp/signings")).isTrue();
    }

    @Test
    void 共用接口开通任一相关模块即放行() {
        // 营收概览：只开通大屏也能读
        assertThat(call(Set.of("bigscreen"), "GET", "/api/revenue/overview")).isTrue();
        // 策略下发：只开通光储充也能用
        assertThat(call(Set.of("evcs"), "PUT", "/api/devices/strategy")).isTrue();
        assertThat(call(Set.of("evcs"), "GET", "/api/devices/12/strategy")).isTrue();
    }

    @Test
    void 读写分离规则_告警记录首页可读但确认需告警模块() {
        assertThat(call(Set.of("dashboard"), "GET", "/api/alert/records")).isTrue();
        assertThatThrownBy(() -> call(Set.of("dashboard"), "PUT", "/api/alert/records/3/ack"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 公共接口不校验模块() {
        assertThat(call(Set.of(), "GET", "/api/sites")).isTrue();
        assertThat(call(Set.of(), "GET", "/api/devices/5")).isTrue();
        assertThat(call(Set.of(), "GET", "/api/auth/me")).isTrue();
    }

    @Test
    void 站点写操作需要后台模块() {
        assertThatThrownBy(() -> call(Set.of("dashboard"), "DELETE", "/api/sites/1"))
                .isInstanceOf(BusinessException.class);
        assertThat(call(Set.of("admin"), "DELETE", "/api/sites/1")).isTrue();
    }

    @Test
    void 旧会话缺tenantId时受控接口拒绝() {
        TenantModuleInterceptor it = new TenantModuleInterceptor(tenantId -> Set.of("vpp"));
        assertThatThrownBy(() -> it.preHandle(new MockHttpServletRequest("GET", "/api/vpp/signings"),
                new MockHttpServletResponse(), new Object()))
                .isInstanceOf(BusinessException.class);
    }

    @ParameterizedTest
    @CsvSource({
            "GET, /api/dashboard/chargers, evcs",
            "GET, /api/dashboard/energy-ranking, energy",
            "GET, /api/dashboard/site-revenue-ranking, bigscreen",
            "GET, /api/billing/daily, revenue",
            "GET, /api/ai/dispatch/recommend, storage",
            "GET, /api/ai/pv-forecast, energy",
            "POST, /api/devices/products, admin",
            "GET, /api/system/users, admin",
            "PUT, /api/white-label, admin",
            "GET, /api/tariff/schemes, admin"
    })
    void 专属接口映射到对应模块(String method, String uri, String module) {
        assertThat(ModuleAccessRules.requiredModules(method, uri)).containsExactly(module);
    }
}
