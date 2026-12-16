package com.energy.billing.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.energy.billing.entity.BillMonthly;
import com.energy.billing.entity.BillPayment;
import com.energy.billing.mapper.BillMonthlyMapper;
import com.energy.billing.mapper.BillPaymentMapper;
import com.energy.common.context.TenantContext;
import com.energy.common.exception.BusinessException;
import com.energy.enterprise.service.BusinessLedgerService;
import com.energy.enterprise.service.DomainCapabilitySupport.SiteTenant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 月账单确认与收款登记（V79）。
 *
 * <p>状态机 {@code generated → confirmed → paid}：
 * <ul>
 *   <li><b>确认</b>：客户核对无误（CAS generated→confirmed）；逆向不提供——错认走
 *       账单更正流程，审计留痕优先。</li>
 *   <li><b>收款</b>：仅 confirmed 可登记；行锁账单内求和，合计 ≥ totalFee 置 paid
 *       （BigDecimal compareTo，分位即封账）；paid 后拒绝再登。</li>
 *   <li><b>删除</b>：仅本人当日登记且未开发票可删（错录救济口），其余走负向调整
 *       待将来更正流程。V82 起删除为标记撤销（revoked_at），行保留供幂等重放与审计，
 *       撤销行不参与合计/列表，但 request_key 继续占用唯一索引（撤销=永久意图标记，
 *       重放该 key 显式 409）。</li>
 * </ul>
 * 站点可见性经 {@code TenantContext.assertSiteVisible}；越租户访问 404。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BillPaymentService {

    private static final Set<String> METHODS = Set.of("bank", "alipay", "wechat", "offline", "other");
    private static final BigDecimal MAX_PAYMENT = new BigDecimal("9999999999.99");

    private final BillMonthlyMapper billMonthlyMapper;
    private final BillPaymentMapper paymentMapper;
    private final BusinessLedgerService businessLedger;

    /** 确认月账单（generated → confirmed，CAS） */
    @Transactional
    public BillMonthly confirm(Long billId) {
        BillMonthly bill = lockOwnedBill(billId);
        TenantContext.assertSiteVisible(bill.getSiteId());
        if (!"generated".equals(bill.getStatus())) {
            throw new BusinessException(409, "仅 generated 状态可确认，当前: " + bill.getStatus());
        }
        int updated = billMonthlyMapper.casStatus(billId, "generated", "confirmed");
        if (updated != 1) {
            throw new BusinessException(409, "账单状态已变化，请刷新后重试");
        }
        businessLedger.confirmBill(siteOf(bill), bill.getId(), bill.getBillMonth(), bill.getTotalFee());
        log.info("event=bill.monthly.confirmed billId={} siteId={} month={}",
                billId, bill.getSiteId(), bill.getBillMonth());
        return ownedBill(billId);
    }

    /**
     * 登记一笔收款；合计 ≥ totalFee 时置 paid。
     *
     * <p>幂等（V82）：请求带 {@code requestKey}（客户端 UUID，前端同一对话框会话重试
     * 复用同一 key）时，在账单行锁内、状态门之前先查既有登记——同 key 同 payload 重放
     * 直接返回既有行（网络重试/双击不重复登记，paid 账单上的重放也命中）；同 key 不同
     * payload 409 拒绝；命中已撤销行 409（该 key 已被占用，须换新 key）。无 key 的
     * 调用零行为变化。</p>
     */
    @Transactional
    public BillPayment register(Long billId, BillPayment req) {
        BillMonthly bill = lockOwnedBill(billId);
        TenantContext.assertSiteVisible(bill.getSiteId());
        BillPayment replay = replayHit(bill, req);
        if (replay != null) {
            log.info("event=bill.payment.replayed billId={} paymentId={} requestKey={}",
                    billId, replay.getId(), req.getRequestKey());
            return replay;
        }
        if ("generated".equals(bill.getStatus())) {
            throw new BusinessException(409, "账单尚未确认，请先确认再登记收款");
        }
        if ("paid".equals(bill.getStatus())) {
            throw new BusinessException(409, "账单已结清（paid），拒绝再登记");
        }
        if (!"confirmed".equals(bill.getStatus())) {
            throw new BusinessException(409, "仅已确认的月账单可登记收款");
        }
        BillPayment p = validate(bill, req);
        p.setTenantId(bill.getTenantId());
        p.setSiteId(bill.getSiteId());
        p.setBillMonthlyId(billId);
        p.setCreateBy(TenantContext.getUserId());
        p.setRequestKey(trimKey(req.getRequestKey()));
        paymentMapper.insert(p);
        BigDecimal total = paymentMapper.sumPaid(billId);
        businessLedger.receiveBillPayment(siteOf(bill), bill.getId(), p.getId(),
                p.getPaidAt().atZoneSameInstant(ZoneId.systemDefault()).toLocalDate(), p.getAmount());
        if (total.compareTo(bill.getTotalFee()) >= 0) {
            int updated = billMonthlyMapper.casStatus(billId, "confirmed", "paid");
            if (updated != 1) {
                throw new BusinessException(409, "账单状态已变化，本次收款未提交，请刷新后重试");
            }
            log.info("event=bill.monthly.paid billId={} siteId={} month={} paidTotal={}",
                    billId, bill.getSiteId(), bill.getBillMonth(), total);
        } else {
            log.info("event=bill.payment.registered billId={} amount={} paidTotal={}",
                    billId, p.getAmount(), total);
        }
        return p;
    }

    /** 收款列表（撤销行不返回；审计直接查库，接口口径为「有效收款」） */
    public List<BillPayment> list(Long billId) {
        BillMonthly bill = ownedBill(billId);
        TenantContext.assertSiteVisible(bill.getSiteId());
        return paymentMapper.selectList(new LambdaQueryWrapper<BillPayment>()
                .eq(BillPayment::getBillMonthlyId, billId)
                .isNull(BillPayment::getRevokedAt)
                .orderByAsc(BillPayment::getId));
    }

    /**
     * 撤销错录的收款：仅本人当日登记且未开发票。
     *
     * <p>V82：由物理删除改为标记撤销（revoked_at = now）——行保留，request_key 随行
     * 存活并<b>继续占用</b>唯一索引（uq_bill_payment_request_key 对含撤销行在内的
     * 全部非空 key 唯一：撤销是永久意图标记，DB 与本服务 replayHit 的 409 语义一致）；
     * 撤销行不参与合计/列表。reference 部分唯一索引同样不受撤销影响：外部流水号是
     * 不可复用的业务凭据，撤销后重用同号显式 409。撤销后若账单已 paid 且剩余合计
     * &lt; totalFee，回退 confirmed。</p>
     */
    @Transactional
    public void delete(Long billId, Long paymentId) {
        BillMonthly bill = lockOwnedBill(billId);
        TenantContext.assertSiteVisible(bill.getSiteId());
        BillPayment p = paymentMapper.selectById(paymentId);
        if (p == null || !billId.equals(p.getBillMonthlyId())) {
            throw new BusinessException(404, "收款记录不存在");
        }
        if (p.getRevokedAt() != null) {
            return; // 幂等撤销：已撤销的再删一次按成功处理
        }
        Long me = TenantContext.getUserId();
        if (me == null || !me.equals(p.getCreateBy())) {
            throw new BusinessException(403, "仅登记人可删除");
        }
        if (p.getInvoiceNo() != null && !p.getInvoiceNo().isBlank()) {
            throw new BusinessException(409, "已登记发票号的收款不可删除");
        }
        if (p.getCreateTime() == null || p.getCreateTime().isBefore(LocalDateTime.now().toLocalDate().atStartOfDay())) {
            throw new BusinessException(409, "仅当日登记的收款可删除");
        }
        BillPayment revoke = new BillPayment();
        revoke.setId(p.getId());
        revoke.setRevokedAt(OffsetDateTime.now());
        revoke.setUpdateTime(LocalDateTime.now());
        paymentMapper.updateById(revoke);
        businessLedger.voidBillPayment(siteOf(bill), p.getId(), LocalDate.now());
        // paid 时撤销后须重新核对余额（门④R3 major）：无条件回退会在超额登记场景下
        // 留下「已收款 ≥ totalFee 却处于 confirmed」的矛盾态（如先 50 后 100 再删 50）。
        // 正确口径：撤后合计仍 ≥ totalFee → 保持 paid；否则回退 confirmed 重新封账。
        if ("paid".equals(bill.getStatus())) {
            java.math.BigDecimal remaining = paymentMapper.sumPaid(billId);
            if (remaining == null || remaining.compareTo(bill.getTotalFee()) < 0) {
                billMonthlyMapper.casStatus(billId, "paid", "confirmed");
            }
        }
        log.info("event=bill.payment.revoked billId={} paymentId={}", billId, paymentId);
    }

    // ==================== 内部 ====================

    /** 账单所属站点与租户（账务模块只收纯值，不收账单实体）。 */
    private static SiteTenant siteOf(BillMonthly bill) {
        return new SiteTenant(bill.getSiteId(), bill.getTenantId());
    }

    /**
     * 幂等重放检查（行锁内，先于状态门）。无 key 返回 null；命中返回既有行：
     * 未撤销且 payload 逐字段一致 → 返回既有行；payload 不一致或行已撤销 → 409。
     */
    private BillPayment replayHit(BillMonthly bill, BillPayment req) {
        String key = trimKey(req == null ? null : req.getRequestKey());
        if (key == null) {
            return null;
        }
        if (key.length() > 36) {
            throw new BusinessException(400, "requestKey 过长（最多 36 字符）");
        }
        BillPayment prev = paymentMapper.selectOne(new LambdaQueryWrapper<BillPayment>()
                .eq(BillPayment::getBillMonthlyId, bill.getId())
                .eq(BillPayment::getRequestKey, key)
                .orderByDesc(BillPayment::getId)
                .last("LIMIT 1"));
        if (prev == null) {
            return null;
        }
        if (prev.getRevokedAt() != null) {
            throw new BusinessException(409, "该幂等键已被撤销登记占用，请更换 requestKey");
        }
        if (!samePayload(prev, req)) {
            throw new BusinessException(409, "该幂等键已用于不同的收款内容，请更换 requestKey");
        }
        return prev;
    }

    /** 重放 payload 一致性：金额（数值等值）、收款时间（同一时刻，见 canonicalInstant）、方式、外部流水号、备注、发票号/时间 */
    private static boolean samePayload(BillPayment prev, BillPayment req) {
        if (prev.getAmount() == null || req == null || req.getAmount() == null
                || prev.getAmount().compareTo(req.getAmount()) != 0) {
            return false;
        }
        // 时间戳按绝对时刻比较（而非 OffsetDateTime.equals 的偏移量敏感比较）：
        // 客户端可能以 +08:00 提交、PG timestamptz 以 UTC 读回（JVM 时区偏移），同一
        // 时刻的两种表示 OffsetDateTime.equals 会误判不等 → 合法重放被 409。精度截断
        // 到微秒（PG timestamptz 存储精度），亚微秒差异不构成「不同 payload」。
        if (!sameInstant(prev.getPaidAt(), req.getPaidAt())
                || !sameInstant(prev.getInvoiceAt(), req.getInvoiceAt())) {
            return false;
        }
        String method = req.getMethod() == null ? "" : req.getMethod().trim();
        if (!method.equals(prev.getMethod())) {
            return false;
        }
        if (!Objects.equals(trimTo(req.getReference(), 64), prev.getReference())) {
            return false;
        }
        if (!Objects.equals(trimTo(req.getInvoiceNo(), 64), prev.getInvoiceNo())) {
            return false;
        }
        return Objects.equals(trimTo(req.getNote(), 255), prev.getNote());
    }

    /** 两个时间戳表示同一时刻（截断到微秒后比较，null 互相等价）；见 samePayload 注释 */
    private static boolean sameInstant(OffsetDateTime a, OffsetDateTime b) {
        return Objects.equals(canonicalInstant(a), canonicalInstant(b));
    }

    /**
     * 归一化到 UTC 且截断到微秒（PG timestamptz 的存储精度）：登记入库与重放比较
     * 共用同一口径，保证「写进去什么、比出来就什么」。
     */
    private static OffsetDateTime canonicalInstant(OffsetDateTime t) {
        return t == null ? null : t.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    private static String trimKey(String key) {
        if (key == null) {
            return null;
        }
        String t = key.trim();
        return t.isEmpty() ? null : t;
    }

    /**
     * 账单归属判定（复审 G-2）：默认「会话租户==账单租户」，否则 404 不泄露存在性；
     * 平台超管（crossTenant）豁免租户比对——账单列表对超管本就不过滤（applySiteScope），
     * 平台侧代客户确认/收款与列表所见一致；仍加站点可见守卫兜底。
     */
    private BillMonthly ownedBill(Long billId) {
        BillMonthly bill = billMonthlyMapper.selectById(billId);
        if (bill == null || (!TenantContext.isCrossTenant() && !TenantContext.getTenantId().equals(bill.getTenantId()))) {
            throw new BusinessException(404, "账单不存在");
        }
        com.energy.common.context.TenantContext.assertSiteVisible(bill.getSiteId());
        return bill;
    }

    /** SELECT FOR UPDATE 锁账单行：并发最后一笔置 paid 的竞态在行锁内收敛（租户口径同 {@link #ownedBill}） */
    private BillMonthly lockOwnedBill(Long billId) {
        BillMonthly bill = billMonthlyMapper.lockById(billId);
        if (bill == null || (!TenantContext.isCrossTenant() && !TenantContext.getTenantId().equals(bill.getTenantId()))) {
            throw new BusinessException(404, "账单不存在");
        }
        com.energy.common.context.TenantContext.assertSiteVisible(bill.getSiteId());
        return bill;
    }

    private BillPayment validate(BillMonthly bill, BillPayment req) {
        if (req == null || req.getAmount() == null || req.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException(400, "收款金额须大于 0");
        }
        if (req.getAmount().stripTrailingZeros().scale() > 2) {
            throw new BusinessException(400, "收款金额最多 2 位小数");
        }
        if (req.getAmount().compareTo(MAX_PAYMENT) > 0) {
            throw new BusinessException(400, "单笔收款金额最多 " + MAX_PAYMENT.toPlainString());
        }
        if (req.getPaidAt() == null) {
            throw new BusinessException(400, "收款时间不能为空");
        }
        String method = req.getMethod() == null ? "" : req.getMethod().trim();
        if (!METHODS.contains(method)) {
            throw new BusinessException(400, "收款方式仅支持 " + String.join(" / ", METHODS));
        }
        String reference = trimTo(req.getReference(), 64);
        if (reference != null) {
            Long cnt = paymentMapper.selectCount(new LambdaQueryWrapper<BillPayment>()
                    .eq(BillPayment::getBillMonthlyId, bill.getId())
                    .eq(BillPayment::getReference, reference));
            if (cnt > 0) {
                throw new BusinessException(409, "流水号已存在: " + reference);
            }
        }
        BillPayment p = new BillPayment();
        p.setAmount(req.getAmount());
        // 入库前归一化到 UTC+微秒（canonicalInstant）：与重放比较同口径——否则客户端
        // 以非 UTC 偏移提交的时间经 PG timestamptz 往返（UTC 存储/JVM 时区读回）后，
        // 重放比较会误判 payload 不一致（409）。亚微秒精度被 PG 丢弃，写入前先截断。
        p.setPaidAt(canonicalInstant(req.getPaidAt()));
        p.setMethod(method);
        p.setReference(reference);
        p.setInvoiceNo(trimTo(req.getInvoiceNo(), 64));
        p.setInvoiceAt(canonicalInstant(req.getInvoiceAt()));
        p.setNote(trimTo(req.getNote(), 255));
        return p;
    }

    private static String trimTo(String s, int max) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : (t.length() > max ? t.substring(0, max) : t);
    }
}
