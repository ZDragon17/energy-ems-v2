package com.energy.dashboard;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.dashboard.mapper.DashboardConfigMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 可配置看板服务单测：布局校验（类型白名单/内置去重/越界/cptrend 依赖）、草稿发布两态、租户守卫。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DashboardConfigServiceTest {

    @Mock
    private DashboardConfigMapper mapper;

    private DashboardConfigService service;

    @BeforeAll
    static void initMpTableInfo() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                DashboardConfig.class);
    }

    @BeforeEach
    void setUp() {
        service = new DashboardConfigService(mapper, new ObjectMapper());
        TenantContext.setTenantId(1L);
        lenient().when(mapper.insert(any(DashboardConfig.class))).thenAnswer(inv -> {
            inv.getArgument(0, DashboardConfig.class).setId(1L);
            return 1;
        });
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private static String layout(String... cards) {
        return "{\"cards\":[" + String.join(",", cards) + "]}";
    }

    private static final String POWER =
            "{\"id\":\"c1\",\"type\":\"power-curve\",\"title\":\"p\",\"x\":24,\"y\":96,\"w\":900,\"h\":400}";

    @Test
    @DisplayName("合法布局通过：内置类型 + cptrend 带 code")
    void validLayouts() {
        service.create("A", layout(POWER,
                "{\"id\":\"c2\",\"type\":\"cptrend\",\"title\":\"t\",\"x\":940,\"y\":96,\"w\":500,\"h\":400,"
                        + "\"opts\":{\"code\":\"site_power\"}}"));
        verifySavedLayoutContainsCardType("A", "cptrend");
    }

    @Test
    @DisplayName("非法布局拒绝：未知类型 / 内置重复 / 越界 / cptrend 缺 code")
    void invalidLayouts() {
        assertThrows(BusinessException.class,
                () -> service.create("A", layout("{\"id\":\"x\",\"type\":\"video\",\"x\":0,\"y\":0,\"w\":300,\"h\":200}")));
        assertThrows(BusinessException.class, () -> service.create("A", layout(POWER, POWER)));
        assertThrows(BusinessException.class, () -> service.create("A",
                layout("{\"id\":\"x\",\"type\":\"soc\",\"x\":1800,\"y\":0,\"w\":300,\"h\":200}")));
        assertThrows(BusinessException.class, () -> service.create("A",
                layout("{\"id\":\"x\",\"type\":\"cptrend\",\"x\":0,\"y\":0,\"w\":300,\"h\":200}")));
        assertThrows(BusinessException.class, () -> service.create("A", "not-json"));
    }

    @Test
    @DisplayName("发布：draft 原样复制到 published 并记录时间")
    void publishCopiesDraft() {
        DashboardConfig config = service.create("A", layout(POWER));
        when(mapper.selectById(1L)).thenReturn(config);
        DashboardConfig published = service.publish(1L);
        assertEquals(config.getDraftJson(), published.getPublishedJson());
    }

    @Test
    @DisplayName("跨租户看板 404")
    void crossTenant404() {
        DashboardConfig other = new DashboardConfig();
        other.setId(9L);
        other.setTenantId(2L);
        when(mapper.selectById(9L)).thenReturn(other);
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.publish(9L)).getCode());
    }

    /**
     * 真断言：捕获 insert 实参（service 实际落库的 payload），校验 draftJson 含目标卡片类型。
     * 旧实现自己 new 一个 saved 对象 stub 进 selectById 再断言「自己构造的字符串 contains
     * 自己」——恒真假绿，create 的落库内容从未被验证。
     */
    private void verifySavedLayoutContainsCardType(String name, String type) {
        org.mockito.ArgumentCaptor<DashboardConfig> captor =
                org.mockito.ArgumentCaptor.forClass(DashboardConfig.class);
        org.mockito.Mockito.verify(mapper).insert(captor.capture());
        DashboardConfig saved = captor.getValue();
        assertEquals(name, saved.getName());
        assertTrue(saved.getDraftJson().contains(type),
                "落库 draftJson 应含卡片类型 " + type + ": " + saved.getDraftJson());
    }
}
