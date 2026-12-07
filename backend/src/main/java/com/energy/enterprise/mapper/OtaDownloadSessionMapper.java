package com.energy.enterprise.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.enterprise.entity.OtaDownloadSession;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** OTA 下载会话 Mapper。 */
public interface OtaDownloadSessionMapper extends BaseMapper<OtaDownloadSession> {

    @Select("SELECT * FROM ota_download_session WHERE id = #{id} FOR UPDATE")
    OtaDownloadSession lockById(@Param("id") Long id);
}
