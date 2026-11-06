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
    void 策略评估历史与策略接口同属储能或光储充模块() {
        // 回归：评估历史曾落入 /api/devices/** 读公共兜底，未开通储能的租户也能访问
        assertThatThrownBy(() -> call(Set.of("dashboard"), "GET", "/api/devices/12/strategy/evaluations"))
                .isInstanceOf(BusinessException.class);
        assertThat(call(Set.of("storage"), "GET", "/api/devices/12/strategy/evaluations")).isTrue();
        assertThat(call(Set.of("evcs"), "GET", "/api/devices/12/strategy/evaluations")).isTrue();
        // 策略回显本身（无尾段）同样受限：证明 /strategy/** 匹配零段，而不是落到设备读公共兜底
        assertThatThrownBy(() -> call(Set.of("dashboard"), "GET", "/api/devices/12/strategy"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 当前用户菜单与模块无关_后台管理其余接口仍需后台模块() {
        assertThat(call(Set.of("dashboard"), "GET", "/api/system/users/me/menus")).isTrue();
        assertThatThrownBy(() -> call(Set.of("dashboard"), "GET", "/api/system/users"))
                .isInstanceOf(BusinessException.class);
    }
    @Test
    void 白标读自身租户为登录公共读_写继续平台门() {
        // 回归（闭环批次C）：GET/HEAD 曾与 PUT 同锁 admin 纯平台门，登录客户读自己白标 403。
        // 现读不校验模块（登录仍由 Sa-Token 拦截器强制，服务端按会话租户返回，无 tenantId 参数）；
        // 写继续 admin：平台门（非超管拒）+ admin 模块门。
        assertThat(call(Set.of(), "GET", "/api/white-label")).isTrue();
        assertThat(call(Set.of(), "HEAD", "/api/white-label")).isTrue();
        assertThat(ModuleAccessRules.requiredModules("GET", "/api/white-label")).isNull();
        assertThatThrownBy(() -> call(Set.of("dashboard"), "PUT", "/api/white-label"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("平台管理功能仅平台方可用");
        // 匿名公开读端点语义不变（固定平台租户，不校验模块）
        assertThat(call(Set.of(), "GET", "/api/white-label/public")).isTrue();
    }


    @Test
    void 站点写操作需要后台或资产自助模块() {
        assertThatThrownBy(() -> call(Set.of("dashboard"), "DELETE", "/api/sites/1"))
                .isInstanceOf(BusinessException.class);
        // 资产自助划界：站点/设备写 = admin|asset 双归属——客户开通 asset 即可写自己资产
        //（服务层 assertSiteVisible 隔离；anyOf={admin,asset} 非纯平台门，不触发平台拦截）
        assertThat(call(Set.of("asset"), "DELETE", "/api/sites/1")).isTrue();
        assertThat(call(Set.of("admin"), "DELETE", "/api/sites/1")).isTrue();
    }

    @Test
    void admin门_无会话客户侧fail_closed_平台接口一律拒绝() {
        // 租户开通了 admin 积木也无用——平台管理面按"当前用户"而非"租户开通"判定
        assertThatThrownBy(() -> call(Set.of("dashboard", "admin"), "GET", "/api/system/users"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("平台管理功能仅平台方可用");
        assertThatThrownBy(() -> call(Set.of("dashboard", "admin"), "GET", "/api/operation-logs"))
                .isInstanceOf(BusinessException.class);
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
        assertThat(ModuleAccessRules.requiredModules(method, uri)).contains(module);
    }
}
