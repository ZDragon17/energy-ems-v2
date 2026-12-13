package com.energy.system.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.energy.system.dto.MenuVO;
import com.energy.system.entity.SysMenu;

import java.util.List;

/**
 * 菜单服务。
 */
public interface ISysMenuService extends IService<SysMenu> {

    /**
     * 查询全量菜单并组装为树。
     *
     * @return 菜单树（按 sort 排序）
     */
    List<MenuVO> tree();

    /**
     * 用户可见的菜单页路径列表（C 节点 path）；没有有效模块时为空。
     *
     * <p>语义为「租户模块 ∩ 角色菜单」的交集：租户开通的模块是天花板，
     * 角色菜单分配在其内裁剪。兼容规则：用户所属角色均未做任何菜单分配时
     * （含存量角色），视为继承租户模块下全部菜单页，避免上线后用户被锁死。</p>
     *
     * @param userId 用户 ID
     * @param tenantId 租户 ID（模块开关的归属方）
     * @return 可见菜单页路径（如 /dashboard、/vpp/settlement）
     */
    List<String> visibleMenuPaths(Long userId, Long tenantId);

    /**
     * 用户可见菜单树（M/C 两级，租户模块 ∩ 角色菜单）：前端侧边栏渲染来源。
     *
     * <p>在 {@link #visibleMenuPaths} 的可见路径集之上构建并剪枝：
     * C 节点可访问或属于过期模块时保留，后者标记 locked；M 目录存在入选子节点才保留，排序与 {@link #tree} 同口径。</p>
     *
     * @param userId 用户 ID
     * @param tenantId 租户 ID
     * @return 剪枝后的菜单树（可访问与锁定路径均为空时返回空列表）
     */
    List<MenuVO> visibleMenuTree(Long userId, Long tenantId);

    /**
     * 新增菜单（平台侧菜单管理，仅超管调用）。
     *
     * <p>C 菜单的 path 必须已登记到 {@link ModuleCatalog}（moduleOf 可解析），
     * 否则菜单树按模块剪枝时对租户不可见、防漂移测试也会失败。</p>
     *
     * @param menu 菜单（type=M/C/F；C 必填 path）
     * @return 创建后的菜单节点
     */
    MenuVO create(SysMenu menu);

    /**
     * 更新菜单（平台侧菜单管理，仅超管调用；null 字段不更新）。
     *
     * @param menu 菜单（id 必填）
     * @return 更新后的菜单节点
     */
    MenuVO update(SysMenu menu);

    /**
     * 删除菜单（平台侧菜单管理，仅超管调用；有子菜单拒绝，先清角色-菜单关联再物理删）。
     *
     * @param id 菜单 ID
     */
    void deleteMenu(Long id);
}
