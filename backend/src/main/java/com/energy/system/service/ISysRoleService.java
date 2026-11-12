package com.energy.system.service;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.IService;
import com.energy.system.dto.RoleSaveReq;
import com.energy.system.dto.RoleVO;
import com.energy.system.entity.SysRole;

import java.util.List;

/**
 * 角色服务。
 */
public interface ISysRoleService extends IService<SysRole> {

    /**
     * 分页查询角色。
     *
     * @param pageNum            页码
     * @param pageSize           每页条数
     * @param name               角色名称模糊匹配，可空
     * @param includeTenantRoles 平台视角是否包含租户角色（仅平台分支生效；租户分支恒见本租户
     *                           全部角色）。角色管理页传 false 只见平台全局角色（所见即所得，
     *                           租户的内置锚点与自建角色都在各租户门户维护）；
     *                           用户管理角色选择器传 true 拿全量、由前端按所编辑用户租户过滤
     * @return 分页结果
     */
    Page<RoleVO> pageRoles(int pageNum, int pageSize, String name, boolean includeTenantRoles);

    /**
     * 新增或修改角色。
     *
     * @param req 角色信息
     */
    void saveRole(RoleSaveReq req);

    /**
     * 删除角色（同时清除角色-菜单绑定）。
     *
     * @param id 角色ID
     */
    void deleteRole(Long id);

    /**
     * 给角色分配菜单（全量覆盖）。
     *
     * @param roleId  角色ID
     * @param menuIds 菜单ID列表
     */
    void assignMenus(Long roleId, List<Long> menuIds);

    /**
     * 查询角色已分配的菜单ID列表。
     *
     * @param roleId 角色ID
     * @return 菜单ID列表
     */
    List<Long> getMenuIds(Long roleId);
}
