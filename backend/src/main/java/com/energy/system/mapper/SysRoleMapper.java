package com.energy.system.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.system.entity.SysRole;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 角色 Mapper。自定义 SQL 位于 resources/mapper/system/SysRoleMapper.xml。
 */
@Mapper
public interface SysRoleMapper extends BaseMapper<SysRole> {

    /**
     * 查用户绑定的角色 code 集合。
     *
     * @param userId 用户ID
     * @return 角色 code 列表
     */
    List<String> selectRoleCodesByUserId(@Param("userId") Long userId);
}
