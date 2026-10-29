package com.energy.system.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.system.dto.MenuVO;
import com.energy.system.entity.SysMenu;
import com.energy.system.mapper.SysMenuMapper;
import com.energy.system.service.ISysMenuService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 菜单服务实现。
 */
@Service
public class SysMenuServiceImpl extends ServiceImpl<SysMenuMapper, SysMenu> implements ISysMenuService {

    /**
     * {@inheritDoc}
     */
    @Override
    public List<MenuVO> tree() {
        LambdaQueryWrapper<SysMenu> qw = new LambdaQueryWrapper<>();
        qw.orderByAsc(SysMenu::getSort);
        List<SysMenu> menus = baseMapper.selectList(qw);

        Map<Long, MenuVO> nodeMap = new HashMap<>();
        List<MenuVO> roots = new ArrayList<>();
        for (SysMenu m : menus) {
            nodeMap.put(m.getId(), toVO(m));
        }
        for (SysMenu m : menus) {
            MenuVO node = nodeMap.get(m.getId());
            Long pid = m.getParentId() == null ? 0L : m.getParentId();
            if (pid == 0L || !nodeMap.containsKey(pid)) {
                roots.add(node);
            } else {
                nodeMap.get(pid).getChildren().add(node);
            }
        }
        sortTree(roots);
        return roots;
    }

    /**
     * 递归排序树节点（按 sort 升序）。
     *
     * @param nodes 节点列表
     */
    private void sortTree(List<MenuVO> nodes) {
        nodes.sort(Comparator.comparing(MenuVO::getSort, Comparator.nullsLast(Comparator.naturalOrder())));
        nodes.forEach(n -> sortTree(n.getChildren()));
    }

    /**
     * 实体转 VO。
     *
     * @param m 菜单实体
     * @return VO
     */
    private MenuVO toVO(SysMenu m) {
        MenuVO vo = new MenuVO();
        vo.setId(m.getId());
        vo.setParentId(m.getParentId());
        vo.setName(m.getName());
        vo.setType(m.getType());
        vo.setPath(m.getPath());
        vo.setComponent(m.getComponent());
        vo.setPerm(m.getPerm());
        vo.setIcon(m.getIcon());
        vo.setSort(m.getSort());
        return vo;
    }
}
