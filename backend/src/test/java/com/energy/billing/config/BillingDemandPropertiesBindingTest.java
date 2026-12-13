package com.energy.billing.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 月需量正式结算进线表配置通道锁定测试（复审 B-3）。
 *
 * <p>{@code BillingDemandProperties} 是部署配置（非 API/schema 契约）。运维配置通道
 * 经本测试锁定口径：</p>
 * <ul>
 *   <li><b>可用通道</b>：properties/YAML 路径 {@code energy.billing.demand.meters-by-site.<siteId>}
 *       = 逗号分隔 SN 列表——典型用法：环境变量 {@code SPRING_CONFIG_ADDITIONAL_LOCATION}
 *       指向挂载的覆盖 yml（Spring Boot 标准能力，无需改代码）；</li>
 *   <li><b>不可用通道（锁定此事实）</b>：环境变量无法直接绑定 {@code Map<String, List<String>>}
 *       的站点键——{@code ENERGY_BILLING_DEMAND_METERSBYSITE_1} 一类变量静默不生效
 *       （SystemEnvironmentPropertyMapper 不支持嵌套 Map+List 的 env 形式）。
 *       若未来 Spring Boot 升级改变了该行为，本测试会失败提示修订运维文档。</li>
 * </ul>
 */
class BillingDemandPropertiesBindingTest {

    @Test
    @DisplayName("properties 路径 meters-by-site.<siteId> 绑定 SN 列表（覆盖 yml 通道）")
    void should_bindMetersBySite_fromPropertiesStylePath() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("override-yml",
                Map.of("energy.billing.demand.meters-by-site.1", "METER-A,METER-B")));

        BillingDemandProperties props = Binder.get(env)
                .bind("energy.billing.demand", Bindable.of(BillingDemandProperties.class))
                .get();

        assertEquals(List.of("METER-A", "METER-B"), props.metersFor(1L),
                "覆盖 yml 中 meters-by-site.1 应绑定站点 1 的进线表 SN 列表");
        assertEquals(List.of(), props.metersFor(2L), "未配置站点返回空列表（不出正式需量账）");
    }

    @Test
    @DisplayName("环境变量 ENERGY_BILLING_DEMAND_METERSBYSITE_1 不生效（锁定限制，文档如实）")
    void envVar_should_notBindMapKey() {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().addFirst(new SystemEnvironmentPropertySource("test-env",
                Map.of("ENERGY_BILLING_DEMAND_METERSBYSITE_1", "METER-A,METER-B")));

        // env 变量无法绑定 Map<String, List<String>> 的站点键：bind 结果为空（No value bound）。
        // 若该断言失败，说明 Spring Boot 行为已变化，需同步修订 .env.example/运维文档口径。
        assertThrows(Exception.class, () -> Binder.get(env)
                .bind("energy.billing.demand", Bindable.of(BillingDemandProperties.class))
                .get());
    }
}
