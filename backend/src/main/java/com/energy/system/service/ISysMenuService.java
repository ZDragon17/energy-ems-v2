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
}
