package com.energy.vpp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.vpp.entity.VppSigning;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * VPP 签约 Mapper。
 */
public interface VppSigningMapper extends BaseMapper<VppSigning> {

    /**
     * 行锁读取签约（同一签约上的结算/补录/修订/解约串行化，防止并发漏算）。
     *
     * @param id 签约ID
     * @return 签约，不存在返回 null
     */
    @Select("SELECT * FROM vpp_signing WHERE id = #{id} FOR UPDATE")
    VppSigning selectForUpdate(@Param("id") Long id);
}
