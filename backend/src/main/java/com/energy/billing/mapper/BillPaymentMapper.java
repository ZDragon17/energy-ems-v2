package com.energy.billing.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.billing.entity.BillPayment;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;

/**
 * 收款流水 Mapper。自定义 SQL 位于 resources/mapper/billing/BillPaymentMapper.xml。
 */
public interface BillPaymentMapper extends BaseMapper<BillPayment> {

    /** 行锁内合计（FOR UPDATE 由服务层的账单行锁保证一致性窗口）；撤销行不参与合计（V82） */
    BigDecimal sumPaid(@Param("billId") Long billId);
}
