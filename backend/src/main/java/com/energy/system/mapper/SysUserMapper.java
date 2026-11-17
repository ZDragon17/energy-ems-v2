package com.energy.system.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.system.entity.SysUser;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 系统用户 Mapper。
 */
@Mapper
public interface SysUserMapper extends BaseMapper<SysUser> {

    /**
     * 查租户内启用的租户管理员（admin 角色码）用户 ID：站点集合变更后刷新其会话快照用。
     *
     * @param tenantId 租户ID
     * @return 用户 ID 列表
     */
    @Select("SELECT DISTINCT u.id FROM sys_user u "
            + "JOIN sys_user_role ur ON ur.user_id = u.id "
            + "JOIN sys_role r ON r.id = ur.role_id "
            + "WHERE u.tenant_id = #{tenantId} AND u.deleted = 0 AND u.status = 1 AND r.code = 'admin'")
    List<Long> selectTenantAdminIds(Long tenantId);
}
