package com.energy.billing.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.energy.billing.entity.BillPayment;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;

/**
 * 收款流水 Mapper。
 */
public interface BillPaymentMapper extends BaseMapper<BillPayment> {

    /** 行锁内合计（FOR UPDATE 由服务层的账单行锁保证一致性窗口）；撤销行不参与合计（V82） */
    @Select("SELECT COALESCE(SUM(amount), 0) FROM bill_payment "
            + "WHERE bill_monthly_id = #{billId} AND revoked_at IS NULL")
    BigDecimal sumPaid(@Param("billId") Long billId);
}
