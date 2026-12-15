package com.energy.enterprise.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.common.exception.BusinessException;
import com.energy.enterprise.dto.DomainCapabilityRequests.GlLine;
import com.energy.enterprise.dto.DomainCapabilityRequests.GlPosting;
import com.energy.enterprise.dto.DomainCapabilityRequests.GlReversal;
import com.energy.enterprise.entity.GlAccountingPeriod;
import com.energy.enterprise.entity.GlEntry;
import com.energy.enterprise.mapper.GlAccountingPeriodMapper;
import com.energy.enterprise.mapper.GlEntryMapper;
import com.energy.enterprise.service.DomainCapabilitySupport.SiteTenant;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Objects;

/**
 * 将已确认的业务金额和总账凭证写在同一个本地事务中。
 *
 * <p>入参一律为<b>纯值</b>（站点/租户、来源类型与来源单号、业务日期、金额、摘要），
 * 不接收 bill/vpp 等业务模块的实体：enterprise 是被 billing、vpp、evcs 依赖的下层账务模块，
 * 若反过来引用业务实体会形成模块循环。业务侧各自负责把实体拆成纯值再调用。</p>
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class BusinessLedgerService {

    static final String MONTHLY_BILL = "ems_monthly_bill";
    static final String BILL_RECEIPT = "ems_bill_receipt";
    static final String CHARGE_SESSION = "ems_charge_session";
    static final String VPP_SETTLEMENT = "ems_vpp_settlement";

    private static final Account BILL_RECEIVABLE = new Account("EMS_AUTO_BILL_AR", "电费应收", "asset", "debit");
    private static final Account BILL_REVENUE = new Account("EMS_AUTO_BILL_REVENUE", "电费收入", "revenue", "credit");
    private static final Account RECEIPTS = new Account("EMS_AUTO_RECEIPTS", "已登记收款", "asset", "debit");
    private static final Account LEGACY_CLEARING = new Account("EMS_AUTO_LEGACY_CLEAR", "历史账单收款待核销", "liability", "credit");
    private static final Account CHARGE_RECEIVABLE = new Account("EMS_AUTO_CHARGE_AR", "充电应收", "asset", "debit");
    private static final Account CHARGE_REVENUE = new Account("EMS_AUTO_CHARGE_REVENUE", "充电服务收入", "revenue", "credit");
    private static final Account VPP_RECEIVABLE = new Account("EMS_AUTO_VPP_AR", "VPP 补偿应收", "asset", "debit");
    private static final Account VPP_REVENUE = new Account("EMS_AUTO_VPP_REVENUE", "VPP 补偿收入", "revenue", "credit");

    private final FinanceLedgerService ledger;
    private final GlAccountingPeriodMapper periodMapper;
    private final GlEntryMapper entryMapper;
    private final JdbcTemplate jdbc;

    static boolean isAutomaticSource(String sourceType) {
        return MONTHLY_BILL.equals(sourceType) || BILL_RECEIPT.equals(sourceType)
                || CHARGE_SESSION.equals(sourceType) || VPP_SETTLEMENT.equals(sourceType);
    }

    /** 确认月账单：按账单所属月末计提电费应收与收入。 */
    public void confirmBill(SiteTenant site, Long billId, String billMonth, BigDecimal totalFee) {
        post(site, MONTHLY_BILL, billId, YearMonth.parse(billMonth).atEndOfMonth(),
                "确认月电费账单", totalFee, BILL_RECEIVABLE, BILL_REVENUE);
    }

    /**
     * 登记账单收款。
     *
     * @param site        站点与租户
     * @param billId      账单主键（用于判断是否已确认计提）
     * @param paymentId   收款主键
     * @param paymentDate 收款日期（业务日期，已由调用方折算到系统时区）
     * @param amount      收款金额
     */
    public void receiveBillPayment(SiteTenant site, Long billId, Long paymentId,
                                   LocalDate paymentDate, BigDecimal amount) {
        boolean recognized = !sourceLines(site, MONTHLY_BILL, billId).isEmpty();
        post(site, BILL_RECEIPT, paymentId, paymentDate, "登记月电费收款，账单 #" + billId,
                amount, RECEIPTS, recognized ? BILL_RECEIVABLE : LEGACY_CLEARING);
    }

    /** 撤销一笔已登记收款。 */
    public void voidBillPayment(SiteTenant site, Long paymentId, LocalDate date) {
        reverse(site, BILL_RECEIPT, paymentId, date, "撤销收款 #" + paymentId);
    }

    public void finishCharge(Long tenantId, Long siteId, Long chargeId, LocalDate date, BigDecimal total) {
        post(new SiteTenant(siteId, tenantId), CHARGE_SESSION, chargeId, date, "充电会话结算",
                total, CHARGE_RECEIVABLE, CHARGE_REVENUE);
    }

    /** VPP 补偿结算。 */
    public void settleVpp(SiteTenant site, Long settlementId, String period, BigDecimal total) {
        post(site, VPP_SETTLEMENT, settlementId, YearMonth.parse(period).atEndOfMonth(),
                "VPP 补偿结算", total, VPP_RECEIVABLE, VPP_REVENUE);
    }

    /**
     * VPP 结算更正：冲销原结算，再按新金额过账。
     *
     * @param site              站点与租户
     * @param previousId        原结算主键
     * @param replacementId     新结算主键
     * @param period            新结算所属账期（yyyy-MM）
     * @param date              更正业务日期
     * @param replacementTotal  新结算金额
     */
    public void correctVpp(SiteTenant site, Long previousId, Long replacementId,
                           String period, LocalDate date, BigDecimal replacementTotal) {
        reverse(site, VPP_SETTLEMENT, previousId, date, "VPP 更正，原结算 #" + previousId);
        post(site, VPP_SETTLEMENT, replacementId, date, "VPP 更正，所属账期 " + period,
                replacementTotal, VPP_RECEIVABLE, VPP_REVENUE);
    }

    private void post(SiteTenant site, String source, Long id, LocalDate sourceDate, String description,
                      BigDecimal amount, Account debit, Account credit) {
        if (amount.signum() == 0) {
            return;
        }
        LocalDate postingDate = postingDate(site, sourceDate);
        ensureAccount(site.tenantId(), debit);
        ensureAccount(site.tenantId(), credit);
        GlPosting request = new GlPosting();
        request.setSiteId(site.siteId());
        request.setPeriod(YearMonth.from(postingDate).toString());
        request.setEntryDate(postingDate);
        request.setSourceType(source);
        request.setSourceId(Objects.requireNonNull(id).toString());
        request.setDescription(postingDate.equals(sourceDate) ? description : description + "，业务日期 " + sourceDate);
        String debitDirection = amount.signum() > 0 ? "debit" : "credit";
        String creditDirection = amount.signum() > 0 ? "credit" : "debit";
        request.setLines(List.of(line(debit, debitDirection, amount.abs()), line(credit, creditDirection, amount.abs())));
        ledger.post(site, request);
    }

    private void reverse(SiteTenant site, String source, Long id, LocalDate date, String reason) {
        List<GlEntry> originals = sourceLines(site, source, id);
        if (originals.isEmpty()) {
            return; // 历史单据或零金额单据没有可冲销分录
        }
        LocalDate postingDate = postingDate(site, date);
        GlReversal request = new GlReversal();
        request.setSiteId(site.siteId());
        request.setEntryNo(originals.getFirst().getEntryNo());
        request.setPeriod(YearMonth.from(postingDate).toString());
        request.setEntryDate(postingDate);
        request.setReason(reason);
        ledger.reverse(site, request, originals);
    }

    private List<GlEntry> sourceLines(SiteTenant site, String source, Long id) {
        return entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, site.tenantId())
                .eq(GlEntry::getSiteId, site.siteId())
                .eq(GlEntry::getSourceType, source)
                .eq(GlEntry::getSourceId, id.toString())
                .orderByAsc(GlEntry::getLineNo));
    }

    private LocalDate postingDate(SiteTenant site, LocalDate sourceDate) {
        LocalDate today = LocalDate.now();
        if (sourceDate.isAfter(today)) {
            sourceDate = today;
        }
        YearMonth sourceMonth = YearMonth.from(sourceDate);
        if (lockOrOpen(site, sourceMonth).equals("open")) {
            return sourceDate;
        }
        YearMonth currentMonth = YearMonth.from(today);
        if (!sourceMonth.equals(currentMonth) && lockOrOpen(site, currentMonth).equals("open")) {
            return today;
        }
        throw new BusinessException(409, "当前会计账期已封账，业务凭证无法过账: " + currentMonth);
    }

    private String lockOrOpen(SiteTenant site, YearMonth month) {
        String period = month.toString();
        jdbc.update("""
                INSERT INTO gl_accounting_period (tenant_id, site_id, period, status, next_entry_seq)
                VALUES (?, ?, ?, 'open', 0) ON CONFLICT (tenant_id, site_id, period) DO NOTHING
                """, site.tenantId(), site.siteId(), period);
        GlAccountingPeriod locked = periodMapper.lockPeriod(site.tenantId(), site.siteId(), period);
        return locked.getStatus();
    }

    private void ensureAccount(Long tenantId, Account account) {
        jdbc.update("""
                INSERT INTO gl_account (tenant_id, code, name, account_type, normal_balance)
                VALUES (?, ?, ?, ?, ?) ON CONFLICT (tenant_id, code) DO NOTHING
                """, tenantId, account.code(), account.name(), account.type(), account.normalBalance());
    }

    private static GlLine line(Account account, String direction, BigDecimal amount) {
        GlLine line = new GlLine();
        line.setAccountCode(account.code());
        line.setDirection(direction);
        line.setAmount(amount);
        return line;
    }

    private record Account(String code, String name, String type, String normalBalance) {}
}
