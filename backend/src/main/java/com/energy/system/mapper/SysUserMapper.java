package com.energy.system.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.system.entity.SysUser;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 系统用户 Mapper。自定义 SQL 位于 resources/mapper/system/SysUserMapper.xml。
 */
@Mapper
public interface SysUserMapper extends BaseMapper<SysUser> {

    /**
     * 查租户内启用的租户管理员（admin 角色码）用户 ID：站点集合变更后刷新其会话快照用。
     *
     * @param tenantId 租户ID
     * @return 用户 ID 列表
     */
    List<Long> selectTenantAdminIds(@Param("tenantId") Long tenantId);
}
