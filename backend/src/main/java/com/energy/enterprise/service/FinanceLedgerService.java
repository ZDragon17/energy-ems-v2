package com.energy.enterprise.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.energy.common.exception.BusinessException;
import com.energy.enterprise.dto.DomainCapabilityRequests;
import com.energy.enterprise.engine.GeneralLedgerEngine;
import com.energy.enterprise.entity.GlAccount;
import com.energy.enterprise.entity.GlAccountingPeriod;
import com.energy.enterprise.entity.GlEntry;
import com.energy.enterprise.mapper.GlAccountMapper;
import com.energy.enterprise.mapper.GlAccountingPeriodMapper;
import com.energy.enterprise.mapper.GlEntryMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 总账服务：科目、会计账期、过账与红字冲销。
 *
 * <p>账期状态机：open → closed（封账，停止新增分录）→ posted（过账，
 * 生成本期汇总）。红字冲销须落入已开启（open）账期，通过原分录状态 CAS
 * 与数据库部分唯一索引 {@code uk_gl_entry_reversal_once} 防止并发双冲销。</p>
 */
@Service
@RequiredArgsConstructor
public class FinanceLedgerService {

    private final GlAccountMapper accountMapper;
    private final GlAccountingPeriodMapper periodMapper;
    private final GlEntryMapper entryMapper;
    private final DomainCapabilitySupport support;

    /** 业务过账自动建科的保留前缀：手工建科不得占用，避免与自动科目撞名或被冒用。 */
    private static final String AUTOMATIC_ACCOUNT_PREFIX = "EMS_AUTO_";

    /** 过账前校验科目在目标租户下存在且启用（防孤儿分录及超管跨租户多行异常）。 */
    private void requireAccounts(Long tenantId, List<GeneralLedgerEngine.EntryLine> lines) {
        Set<String> codes = new HashSet<>();
        for (GeneralLedgerEngine.EntryLine line : lines) {
            codes.add(line.accountCode());
        }
        for (String code : codes) {
            GlAccount account = accountMapper.selectOne(new LambdaQueryWrapper<GlAccount>()
                    .eq(GlAccount::getTenantId, tenantId)
                    .eq(GlAccount::getCode, code));
            if (account == null || !Boolean.TRUE.equals(account.getEnabled())) {
                throw new BusinessException(400, "总账科目不存在或已停用: " + code);
            }
        }
    }

    /** 登记总账科目。 */
    public GlAccount createAccount(DomainCapabilityRequests.GlAccountRequest request) {
        if (request == null || request.getCode() == null || request.getCode().isBlank()) {
            throw new BusinessException("科目代码不能为空");
        }
        if (request.getCode().startsWith(AUTOMATIC_ACCOUNT_PREFIX)) {
            throw new BusinessException(400, "该科目代码前缀由业务过账保留");
        }
        // 科目是租户级主数据：带站点时按站点所属租户归属（超管跨租户用），否则按当前租户。
        Long tenantId = request.getSiteId() == null
                ? support.currentTenantId()
                : support.requireSiteAndTenant(request.getSiteId()).tenantId();
        if (accountMapper.selectCount(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getCode, request.getCode())) > 0) {
            throw new BusinessException(409, "科目代码已存在: " + request.getCode());
        }
        GlAccount account = new GlAccount();
        account.setTenantId(tenantId);
        account.setCode(request.getCode());
        account.setName(request.getName() == null ? request.getCode() : request.getName());
        account.setAccountType(request.getAccountType() == null ? "asset" : request.getAccountType());
        account.setNormalBalance(request.getNormalBalance() == null ? "debit" : request.getNormalBalance());
        account.setCurrency(request.getCurrency() == null ? "CNY" : request.getCurrency());
        account.setEnabled(true);
        account.setCreateTime(LocalDateTime.now());
        try {
            accountMapper.insert(account);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "科目代码已存在: " + request.getCode());
        }
        return account;
    }

    /** 列出目标租户的启用科目，保留列表响应格式。 */
    public List<GlAccount> listAccounts(Long siteId, long page, long size) {
        if (page < 1 || page > Integer.MAX_VALUE || size < 1 || size > 200) {
            throw new BusinessException(400, "科目页码无效或每页条数不在 1 至 200 之间");
        }
        Long tenantId = siteId == null
                ? support.currentTenantId() : support.requireSiteAndTenant(siteId).tenantId();
        return accountMapper.selectPage(new Page<GlAccount>(page, size, false),
                new LambdaQueryWrapper<GlAccount>()
                        .eq(GlAccount::getTenantId, tenantId)
                        .eq(GlAccount::getEnabled, true)
                        .orderByAsc(GlAccount::getCode)).getRecords();
    }

    /** 开启账期（幂等，非事务单行插入可安全处理并发冲突）。 */
    public GlAccountingPeriod openPeriod(Long siteId, String period) {
        if (period == null || period.isBlank()) {
            throw new BusinessException("账期不能为空");
        }
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(siteId);
        GlAccountingPeriod existing = findPeriod(st.tenantId(), st.siteId(), period);
        if (existing != null) {
            return existing;
        }
        GlAccountingPeriod entity = new GlAccountingPeriod();
        entity.setTenantId(st.tenantId());
        entity.setSiteId(st.siteId());
        entity.setPeriod(period);
        entity.setStatus("open");
        entity.setNextEntrySeq(0L);
        entity.setCreateTime(LocalDateTime.now());
        try {
            periodMapper.insert(entity);
            return entity;
        } catch (DuplicateKeyException e) {
            GlAccountingPeriod concurrent = findPeriod(st.tenantId(), st.siteId(), period);
            if (concurrent != null) {
                return concurrent;
            }
            throw new BusinessException(409, "账期创建冲突: " + period);
        }
    }

    /** 封账：closed 之后不再接受新增分录或冲销。 */
    @Transactional
    public GlAccountingPeriod closePeriod(Long siteId, String period) {
        if (period == null || period.isBlank()) {
            throw new BusinessException("账期不能为空");
        }
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(siteId);
        GlAccountingPeriod entity = requireLockedPeriod(st.tenantId(), st.siteId(), period, "账期未开启: ");
        if ("posted".equals(entity.getStatus())) {
            throw new BusinessException(409, "账期已过账，不能再封账");
        }
        entity.setStatus("closed");
        if (entity.getCloseTime() == null) {
            entity.setCloseTime(LocalDateTime.now());
        }
        entity.setUpdateTime(LocalDateTime.now());
        periodMapper.updateById(entity);
        return entity;
    }

    /** 过账：锁账期行分配单调凭证号，借贷必平校验通过后落分录。 */
    @Transactional
    public List<GlEntry> post(DomainCapabilityRequests.GlPosting request) {
        if (request == null) {
            throw new BusinessException("过账请求不能为空");
        }
        if (request.getPeriod() == null || request.getPeriod().isBlank()) {
            throw new BusinessException("账期不能为空");
        }
        if (BusinessLedgerService.isAutomaticSource(request.getSourceType())) {
            throw new BusinessException(400, "自动过账来源由业务流程保留");
        }
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(request.getSiteId());
        return post(st, request);
    }

    /**
     * 业务过账入口（包内）：来源已由 {@link BusinessLedgerService} 校验并置于调用方事务内，
     * 站点/租户由业务侧以纯值给出，不再重复解析。
     */
    List<GlEntry> post(DomainCapabilitySupport.SiteTenant st, DomainCapabilityRequests.GlPosting request) {
        GlAccountingPeriod period = requireLockedPeriod(
                st.tenantId(), st.siteId(), request.getPeriod(), "账期未开启: ");
        if (!"open".equals(period.getStatus())) {
            throw new BusinessException(409, "账期已封账或已过账，拒绝新增分录: " + request.getPeriod());
        }
        long seq = (period.getNextEntrySeq() == null ? 0L : period.getNextEntrySeq()) + 1L;
        period.setNextEntrySeq(seq);
        period.setUpdateTime(LocalDateTime.now());
        periodMapper.updateById(period);

        String entryNo = "GL-" + request.getPeriod() + "-" + String.format("%06d", seq);
        List<GeneralLedgerEngine.EntryLine> lines = new ArrayList<>();
        if (request.getLines() != null) {
            for (DomainCapabilityRequests.GlLine line : request.getLines()) {
                lines.add(new GeneralLedgerEngine.EntryLine(line.getAccountCode(), line.getDirection(),
                        line.getAmount(), line.getTaxAmount(), line.getCurrency(), line.getFxRate()));
            }
        }
        GeneralLedgerEngine.PostingResult posting =
                GeneralLedgerEngine.post(entryNo, request.getEntryDate(), lines);
        requireAccounts(st.tenantId(), lines);
        LocalDate entryDate = request.getEntryDate() == null ? LocalDate.now() : request.getEntryDate();
        List<GlEntry> entities = new ArrayList<>(posting.lines().size());
        int lineNo = 0;
        for (GeneralLedgerEngine.EntryLine line : posting.lines()) {
            GlEntry entity = new GlEntry();
            entity.setTenantId(st.tenantId());
            entity.setSiteId(st.siteId());
            entity.setPeriod(request.getPeriod());
            entity.setEntryNo(entryNo);
            entity.setLineNo(++lineNo);
            entity.setEntryDate(entryDate);
            entity.setSourceType(request.getSourceType() == null ? "manual" : request.getSourceType());
            entity.setSourceId(request.getSourceId());
            entity.setDescription(request.getDescription());
            entity.setAccountCode(line.accountCode());
            entity.setDirection(line.direction());
            entity.setAmount(line.amount());
            entity.setTaxAmount(line.taxAmount());
            entity.setCurrency(line.currency());
            entity.setFxRate(line.fxRate());
            BigDecimal base = line.amount().add(line.taxAmount())
                    .multiply(line.fxRate()).setScale(4, RoundingMode.HALF_UP);
            entity.setBaseAmount(base);
            entity.setStatus("posted");
            entity.setAlgorithmVersion(posting.algorithmVersion());
            entity.setCreateTime(LocalDateTime.now());
            entities.add(entity);
        }
        try {
            for (GlEntry entity : entities) {
                entryMapper.insert(entity);
            }
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "凭证号重复: " + entryNo);
        }
        return entities;
    }

    /** 红字冲销：校验目标账期 open，原子 CAS 原分录状态后生成镜像冲销分录。 */
    @Transactional
    public List<GlEntry> reverse(DomainCapabilityRequests.GlReversal request) {
        if (request == null || request.getEntryNo() == null || request.getEntryNo().isBlank()) {
            throw new BusinessException("冲销必须指定原凭证号");
        }
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(request.getSiteId());
        List<GlEntry> originals = findVoucher(st, request.getEntryNo());
        // 业务凭证只能经来源单据冲正：手工冲销会绕开业务侧的应收/收入勾稽。
        if (originals.stream().anyMatch(entry -> BusinessLedgerService.isAutomaticSource(entry.getSourceType()))
                || reversesAutomaticVoucher(st, originals)) {
            throw new BusinessException(409, "业务凭证须从来源单据冲正");
        }
        return reverse(st, request, originals);
    }

    /** 该凭证若是某张业务凭证的冲销分录，则同样按业务凭证对待。 */
    private boolean reversesAutomaticVoucher(DomainCapabilitySupport.SiteTenant st, List<GlEntry> lines) {
        if (lines.isEmpty() || lines.getFirst().getReversalOf() == null) {
            return false;
        }
        GlEntry source = entryMapper.selectOne(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getId, lines.getFirst().getReversalOf())
                .eq(GlEntry::getTenantId, st.tenantId())
                .eq(GlEntry::getSiteId, st.siteId()));
        return source != null && BusinessLedgerService.isAutomaticSource(source.getSourceType());
    }

    /** 按（租户、站点、凭证号）取整张凭证，行序稳定。包内：供业务冲正直接复用已取到的行。 */
    List<GlEntry> findVoucher(DomainCapabilitySupport.SiteTenant st, String entryNo) {
        return entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, st.tenantId())
                .eq(GlEntry::getSiteId, st.siteId())
                .eq(GlEntry::getEntryNo, entryNo)
                .orderByAsc(GlEntry::getLineNo)
                .orderByAsc(GlEntry::getId));
    }

    /** 冲销核心（包内）：来源校验已由入口或 {@link BusinessLedgerService} 完成。 */
    List<GlEntry> reverse(DomainCapabilitySupport.SiteTenant st, DomainCapabilityRequests.GlReversal request,
                          List<GlEntry> originals) {
        if (originals.isEmpty()) {
            throw new BusinessException(404, "原凭证不存在: " + request.getEntryNo());
        }
        boolean alreadyReversed = originals.stream()
                .anyMatch(entry -> "reversed".equals(entry.getStatus()));
        if (alreadyReversed) {
            throw new BusinessException(409, "该凭证已冲销，不可重复冲销");
        }

        String targetPeriod = (request.getPeriod() == null || request.getPeriod().isBlank())
                ? originals.get(0).getPeriod()
                : request.getPeriod();
        GlAccountingPeriod period = requireLockedPeriod(
                st.tenantId(), st.siteId(), targetPeriod, "目标账期未开启: ");
        if (!"open".equals(period.getStatus())) {
            throw new BusinessException(409,
                    "目标账期已封账或已过账，红字冲销须落入已开启账期: " + targetPeriod);
        }

        // 先用状态 CAS 抢占原分录：并发双冲销只有一个线程能把 posted → reversed
        int transitioned = entryMapper.update(null, new LambdaUpdateWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, st.tenantId())
                .eq(GlEntry::getSiteId, st.siteId())
                .eq(GlEntry::getEntryNo, request.getEntryNo())
                .eq(GlEntry::getStatus, "posted")
                .set(GlEntry::getStatus, "reversed"));
        if (transitioned != originals.size()) {
            throw new BusinessException(409, "该凭证已冲销，不可重复冲销");
        }

        List<GeneralLedgerEngine.EntryLine> lines = new ArrayList<>();
        for (GlEntry original : originals) {
            lines.add(new GeneralLedgerEngine.EntryLine(original.getAccountCode(),
                    original.getDirection(), original.getAmount(), original.getTaxAmount(),
                    original.getCurrency(), original.getFxRate()));
        }
        String reversalNo = buildReversalNo(request.getEntryNo());
        GeneralLedgerEngine.PostingResult posting = GeneralLedgerEngine.reverse(
                reversalNo, request.getEntryDate(), lines);
        requireAccounts(st.tenantId(), lines);
        LocalDate entryDate = request.getEntryDate() == null ? LocalDate.now() : request.getEntryDate();
        List<GlEntry> entities = new ArrayList<>(posting.lines().size());
        int lineNo = 0;
        for (GeneralLedgerEngine.EntryLine line : posting.lines()) {
            GlEntry entity = new GlEntry();
            entity.setTenantId(st.tenantId());
            entity.setSiteId(st.siteId());
            entity.setPeriod(targetPeriod);
            entity.setEntryNo(reversalNo);
            entity.setLineNo(++lineNo);
            entity.setEntryDate(entryDate);
            entity.setSourceType("reversal");
            entity.setSourceId(request.getEntryNo());
            entity.setDescription(request.getReason());
            entity.setAccountCode(line.accountCode());
            entity.setDirection(line.direction());
            entity.setAmount(line.amount());
            entity.setTaxAmount(line.taxAmount());
            entity.setCurrency(line.currency());
            entity.setFxRate(line.fxRate());
            entity.setBaseAmount(line.amount().add(line.taxAmount())
                    .multiply(line.fxRate()).setScale(4, RoundingMode.HALF_UP));
            entity.setReversalOf(originals.get(0).getId());
            entity.setStatus("posted");
            entity.setAlgorithmVersion(posting.algorithmVersion());
            entity.setCreateTime(LocalDateTime.now());
            entities.add(entity);
        }
        try {
            for (GlEntry entity : entities) {
                entryMapper.insert(entity);
            }
        } catch (DuplicateKeyException e) {
            throw new BusinessException(409, "冲销凭证冲突，请勿重复冲销");
        }
        return entities;
    }

    /** 列出账期分录。 */
    public List<GlEntry> listEntries(Long siteId, String period) {
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(siteId);
        return entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, st.tenantId())
                .eq(GlEntry::getSiteId, st.siteId())
                .eq(GlEntry::getPeriod, period)
                .orderByAsc(GlEntry::getEntryNo)
                .orderByAsc(GlEntry::getLineNo)
                .orderByAsc(GlEntry::getId));
    }

    private GlAccountingPeriod findPeriod(Long tenantId, Long siteId, String period) {
        return periodMapper.selectOne(new LambdaQueryWrapper<GlAccountingPeriod>()
                .eq(GlAccountingPeriod::getTenantId, tenantId)
                .eq(GlAccountingPeriod::getSiteId, siteId)
                .eq(GlAccountingPeriod::getPeriod, period));
    }

    private GlAccountingPeriod requireLockedPeriod(Long tenantId, Long siteId, String period, String missingPrefix) {
        GlAccountingPeriod entity = periodMapper.lockPeriod(tenantId, siteId, period);
        if (entity == null) {
            throw new BusinessException(404, missingPrefix + period);
        }
        return entity;
    }

    private static String buildReversalNo(String originalEntryNo) {
        String candidate = originalEntryNo + "-REV";
        return candidate.length() <= 32 ? candidate : candidate.substring(0, 32);
    }
}
