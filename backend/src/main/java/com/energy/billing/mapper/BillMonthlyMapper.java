package com.energy.billing.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.billing.entity.BillMonthly;
import org.apache.ibatis.annotations.Param;

/**
 * 月账单 Mapper。自定义 SQL 位于 resources/mapper/billing/BillMonthlyMapper.xml。
 */
public interface BillMonthlyMapper extends BaseMapper<BillMonthly> {

    /** 行锁（V79 收款登记：并发最后一笔置 paid 的竞态在账单行锁内收敛） */
    BillMonthly lockById(@Param("id") Long id);

    /** CAS 状态迁移（V79 状态机专用；bill_monthly 表无 update_time 列） */
    int casStatus(@Param("id") Long id, @Param("from") String from, @Param("to") String to);
}
