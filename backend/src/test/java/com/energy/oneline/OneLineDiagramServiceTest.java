package com.energy.oneline;

import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.oneline.mapper.OneLineDiagramMapper;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/**
 * 一次图服务单测：svg_json 结构校验（类型白名单/id 唯一/连线端点/坐标越界/绑定合法）、
 * 发布两态、草稿回退、跨租户 404。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OneLineDiagramServiceTest {

    @Mock
    private OneLineDiagramMapper mapper;

    private OneLineDiagramService service;

    @BeforeAll
    static void initMpTableInfo() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                OneLineDiagram.class);
    }

    @Mock
    com.energy.site.mapper.SiteMapper siteMapper;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.when(siteMapper.selectById(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new com.energy.site.entity.Site());
        service = new OneLineDiagramService(mapper, siteMapper, new ObjectMapper());
        TenantContext.setTenantId(1L);
        TenantContext.setVisibleSiteIds(null);
        lenient().when(mapper.insert(any(OneLineDiagram.class))).thenAnswer(inv -> {
            inv.getArgument(0, OneLineDiagram.class).setId(1L);
            return 1;
        });
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private static OneLineDiagram diagram(String svgJson) {
        OneLineDiagram d = new OneLineDiagram();
        d.setId(1L);
        d.setTenantId(1L);
        d.setSiteId(7L);
        d.setName("主接线");
        d.setSvgJson(svgJson);
        d.setEnabled(1);
        return d;
    }

    private static final String VALID_SVG = """
            {"nodes":[
              {"id":"bus1","type":"busbar","x":100,"y":200,"label":"10kV 母线","bindings":[]},
              {"id":"brk1","type":"breaker","x":100,"y":400,"label":"进线开关",
               "bindings":[{"metric":"breakerState","role":"status"},{"metric":"activePower","role":"value"}]},
              {"id":"load1","type":"load","x":100,"y":600,"label":"1# 负荷",
               "bindings":[{"metric":"activePower","role":"value"}]}
            ],"links":[{"from":"bus1","to":"brk1"},{"from":"brk1","to":"load1"}]}""";

    @Test
    @DisplayName("合法结构通过：三类图元 + 遥信/遥测绑定 + 两段连线")
    void validSvgPasses() {
        OneLineDiagram d = service.create(7L, "主接线", VALID_SVG);
        assertEquals(1L, d.getId());
    }

    @Test
    @DisplayName("结构校验：未知类型/重复 id/连线端点不存在/自环/越界/绑定指标非法 全部拒绝")
    void invalidSvgRejected() {
        assertThrows(BusinessException.class, () -> service.create(7L, "x",
                "{\"nodes\":[{\"id\":\"a\",\"type\":\"transformer2\",\"x\":0,\"y\":0}],\"links\":[]}"));
        assertThrows(BusinessException.class, () -> service.create(7L, "x",
                "{\"nodes\":[{\"id\":\"a\",\"type\":\"busbar\",\"x\":0,\"y\":0},"
                        + "{\"id\":\"a\",\"type\":\"load\",\"x\":100,\"y\":0}],\"links\":[]}"));
        assertThrows(BusinessException.class, () -> service.create(7L, "x",
                "{\"nodes\":[{\"id\":\"a\",\"type\":\"busbar\",\"x\":0,\"y\":0}],"
                        + "\"links\":[{\"from\":\"a\",\"to\":\"ghost\"}]}"));
        assertThrows(BusinessException.class, () -> service.create(7L, "x",
                "{\"nodes\":[{\"id\":\"a\",\"type\":\"busbar\",\"x\":0,\"y\":0}],"
                        + "\"links\":[{\"from\":\"a\",\"to\":\"a\"}]}"));
        assertThrows(BusinessException.class, () -> service.create(7L, "x",
                "{\"nodes\":[{\"id\":\"a\",\"type\":\"busbar\",\"x\":5000,\"y\":0}],\"links\":[]}"));
        assertThrows(BusinessException.class, () -> service.create(7L, "x",
                "{\"nodes\":[{\"id\":\"a\",\"type\":\"busbar\",\"x\":0,\"y\":0,"
                        + "\"bindings\":[{\"metric\":\"bad metric!\",\"role\":\"value\"}]}],\"links\":[]}"));
        assertThrows(BusinessException.class, () -> service.create(7L, "x", "not-json"));
    }

    @Test
    @DisplayName("发布：svg 原样复制到 published；未发布图回退草稿 409")
    void publishAndReset() {
        OneLineDiagram d = diagram(VALID_SVG);
        when(mapper.selectById(1L)).thenReturn(d);

        OneLineDiagram published = service.publish(1L);
        assertEquals(VALID_SVG, published.getPublishedJson());

        assertEquals(VALID_SVG, service.resetToPublished(1L).getSvgJson());

        OneLineDiagram neverPublished = diagram("{\"nodes\":[],\"links\":[]}");
        neverPublished.setPublishedJson(null);
        when(mapper.selectById(2L)).thenReturn(neverPublished);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> service.resetToPublished(2L)).getCode());
    }

    @Test
    @DisplayName("跨租户图 404")
    void crossTenant404() {
        OneLineDiagram other = diagram(VALID_SVG);
        other.setTenantId(2L);
        when(mapper.selectById(9L)).thenReturn(other);
        assertEquals(404, assertThrows(BusinessException.class,
                () -> service.publish(9L)).getCode());
    }
}
