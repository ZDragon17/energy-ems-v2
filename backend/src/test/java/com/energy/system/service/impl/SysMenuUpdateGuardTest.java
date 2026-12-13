package com.energy.system.service.impl;

import com.energy.system.entity.SysMenu;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 菜单更新守卫：M→C 类型翻转 + 未登记路径必须被拒（R146b 实证绕过的回归）。
 *
 * <p>此前 update 只在「原类型=C 且改了 path」时校验 ModuleCatalog 登记——
 * 把 M 目录翻转成 C 菜单并塞入未登记路径（如 /r146-bypass）会绕过守卫直接入库，
 * 该菜单随即出现在客户端导航，绕过积木授权的模块门禁。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SysMenuUpdateGuardTest {

    @Mock
    com.energy.system.mapper.SysMenuMapper baseMapper;

    @InjectMocks
    SysMenuServiceImpl service;

    SysMenu existing;

    @BeforeEach
    void setUp() {
        // ServiceImpl.baseMapper 是父类字段（非构造注入），@InjectMocks 不会填——
        // 沿继承链反射注入 mock mapper
        try {
            Class<?> c = service.getClass();
            java.lang.reflect.Field f = null;
            while (c != null && f == null) {
                try { f = c.getDeclaredField("baseMapper"); } catch (NoSuchFieldException e) { c = c.getSuperclass(); }
            }
            if (f == null) throw new NoSuchFieldException("baseMapper not found in hierarchy");
            f.setAccessible(true);
            f.set(service, baseMapper);
        } catch (Exception e) {
            throw new IllegalStateException("注入 baseMapper 失败", e);
        }
        existing = new SysMenu();
        existing.setId(9L);
        existing.setParentId(0L);
        existing.setName("R146B 目录");
        existing.setType("M");
        existing.setPath("/demand");
        when(baseMapper.selectById(9L)).thenReturn(existing);
    }

    @Test
    @DisplayName("M→C 翻转 + 未登记路径 → 拒绝（终态守卫）")
    void typeFlipToUnregisteredPathRejected() {
        SysMenu req = new SysMenu();
        req.setId(9L);
        req.setName("R146B 目录");
        req.setType("C");
        req.setPath("/r146-bypass");
        assertThrows(com.energy.common.exception.BusinessException.class,
                () -> service.update(req),
                "类型翻转为 C 且路径未登记必须拒绝");
    }

    @Test
    @DisplayName("M→C 翻转 + 已登记路径 → 放行（守卫只挡未登记）")
    void typeFlipToRegisteredPathAllowed() {
        // path 唯一性：mock 无同路径行
        when(baseMapper.selectCount(any())).thenReturn(0L);
        SysMenu req = new SysMenu();
        req.setId(9L);
        req.setName("R146B 目录");
        req.setType("C");
        req.setPath("/demand");
        // 更新成功（mock updateById 返回 1）→ 不抛异常即通过
        org.mockito.Mockito.doAnswer(inv -> 1).when(baseMapper).updateById(any(SysMenu.class));
        service.update(req);
    }
}
