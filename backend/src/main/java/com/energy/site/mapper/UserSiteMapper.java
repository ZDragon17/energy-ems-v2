package com.energy.site.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.site.entity.UserSite;
import org.apache.ibatis.annotations.Mapper;

/**
 * 用户-站点绑定 Mapper。
 */
@Mapper
public interface UserSiteMapper extends BaseMapper<UserSite> {
}
