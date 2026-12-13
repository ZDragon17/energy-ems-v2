package com.energy.device.thingmodel.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.device.thingmodel.SunSpecPointMap;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface SunSpecPointMapMapper extends BaseMapper<SunSpecPointMap> {

    /** 当前生效版本（最大 version_no；无映射时按 1 处理） */
    int currentVersion(@Param("productId") Long productId);

    /** 当前生效版本的全部映射；未配置返回空列表，codec 回落内置默认映射 */
    List<SunSpecPointMap> selectCurrent(@Param("productId") Long productId);

    /** 指定历史版本的映射（物模型版本回看用） */
    List<SunSpecPointMap> selectByVersion(@Param("productId") Long productId,
                                          @Param("versionNo") int versionNo);
}
