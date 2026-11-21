package com.energy.workorder.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.workorder.WorkOrder;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 工单 Mapper。 */
public interface WorkOrderMapper extends BaseMapper<WorkOrder> {

    /**
     * 行锁读取：事务内锁行直到提交。
     * 验收关闭等需要校验前置证据（最终处理人/关联告警状态）的流转先锁行再读，
     * 校验窗口内的并发 start/resolve/reopen 被串行化，证据不会被并发改写。
     */
    @Select("SELECT * FROM work_order WHERE id = #{id} FOR UPDATE")
    WorkOrder selectForUpdate(@Param("id") Long id);
}
