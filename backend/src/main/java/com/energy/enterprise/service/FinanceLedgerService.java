package com.energy.enterprise.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 总账服务：科目、会计账期、过账与红字冲销。
 *
 * <p>账期状态机：open → closed（封账，停止新增分录）→ posted（过账，
 * 生成本期汇总）。冲销只允许对 posted 分录执行，生成镜像分录并把原分录
 * 置为 reversed。</p>
 */
@Service
@RequiredArgsConstructor
public class FinanceLedgerService {

    private final GlAccountMapper accountMapper;
    private final GlAccountingPeriodMapper periodMapper;
    private final GlEntryMapper entryMapper;
    private final DomainCapabilitySupport support;

    /** 过账前校验科目存在且启用（防孤儿分录） */
    private void requireAccounts(List<GeneralLedgerEngine.EntryLine> lines) {
        java.util.Set<String> codes = new java.util.HashSet<>();
        for (GeneralLedgerEngine.EntryLine line : lines) {
            codes.add(line.accountCode());
        }
        for (String code : codes) {
            GlAccount account = accountMapper.selectOne(new LambdaQueryWrapper<GlAccount>()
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
        if (accountMapper.selectCount(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getCode, request.getCode())) > 0) {
            throw new BusinessException(409, "科目代码已存在: " + request.getCode());
        }
        GlAccount account = new GlAccount();
        // 科目是租户级主数据：带站点时按站点所属租户归属（超管跨租户用），否则按当前租户。
        Long tenantId = request.getSiteId() == null
                ? support.currentTenantId()
                : support.requireSiteAndTenant(request.getSiteId()).tenantId();
        account.setTenantId(tenantId);
        account.setCode(request.getCode());
        account.setName(request.getName() == null ? request.getCode() : request.getName());
        account.setAccountType(request.getAccountType() == null ? "asset" : request.getAccountType());
        account.setNormalBalance(request.getNormalBalance() == null ? "debit" : request.getNormalBalance());
        account.setCurrency(request.getCurrency() == null ? "CNY" : request.getCurrency());
        account.setEnabled(true);
        account.setCreateTime(LocalDateTime.now());
        accountMapper.insert(account);
        return account;
    }

    /** 列出科目。 */
    public List<GlAccount> listAccounts() {
        return accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getEnabled, true)
                .orderByAsc(GlAccount::getCode));
    }

    /** 开启账期（幂等）。 */
    public GlAccountingPeriod openPeriod(Long siteId, String period) {
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(siteId);
        Long ownedSite = support.requireSiteOwned(siteId);
        GlAccountingPeriod existing = periodMapper.selectOne(
                new LambdaQueryWrapper<GlAccountingPeriod>()
                        .eq(GlAccountingPeriod::getSiteId, ownedSite)
                        .eq(GlAccountingPeriod::getPeriod, period));
        if (existing != null) {
            return existing;
        }
        GlAccountingPeriod entity = new GlAccountingPeriod();
        entity.setTenantId(st.tenantId());
        entity.setSiteId(ownedSite);
        entity.setPeriod(period);
        entity.setStatus("open");
        entity.setCreateTime(LocalDateTime.now());
        periodMapper.insert(entity);
        return entity;
    }

    /** 封账：closed 之后不再接受新增分录。 */
    public GlAccountingPeriod closePeriod(Long siteId, String period) {
        GlAccountingPeriod entity = requirePeriod(siteId, period);
        if ("posted".equals(entity.getStatus())) {
            throw new BusinessException(409, "账期已过账，不能再封账");
        }
        entity.setStatus("closed");
        entity.setCloseTime(LocalDateTime.now());
        entity.setUpdateTime(LocalDateTime.now());
        periodMapper.updateById(entity);
        return entity;
    }

    /** 过账：借贷必平校验通过后落分录。 */
    @Transactional
    public List<GlEntry> post(DomainCapabilityRequests.GlPosting request) {
        if (request == null) {
            throw new BusinessException("过账请求不能为空");
        }
        Long siteId = support.requireSiteOwned(request.getSiteId());
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(request.getSiteId());
        GlAccountingPeriod period = requirePeriod(siteId, request.getPeriod());
        if (!"open".equals(period.getStatus())) {
            throw new BusinessException(409, "账期已封账或已过账，拒绝新增分录: " + request.getPeriod());
        }
        String entryNo = "GL-" + request.getPeriod() + "-"
                + String.format("%06d", nextEntrySequence(siteId, request.getPeriod()));
        List<GeneralLedgerEngine.EntryLine> lines = new ArrayList<>();
        for (DomainCapabilityRequests.GlLine line : request.getLines()) {
            lines.add(new GeneralLedgerEngine.EntryLine(line.getAccountCode(), line.getDirection(),
                    line.getAmount(), line.getTaxAmount(), line.getCurrency(), line.getFxRate()));
        }
        GeneralLedgerEngine.PostingResult posting =
                GeneralLedgerEngine.post(entryNo, request.getEntryDate(), lines);
        requireAccounts(lines);
        LocalDate entryDate = request.getEntryDate() == null ? LocalDate.now() : request.getEntryDate();
        List<GlEntry> entities = new ArrayList<>(posting.lines().size());
        int lineNo = 0;
        for (GeneralLedgerEngine.EntryLine line : posting.lines()) {
            GlEntry entity = new GlEntry();
            entity.setTenantId(st.tenantId());
            entity.setSiteId(siteId);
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
                    .multiply(line.fxRate()).setScale(4, java.math.RoundingMode.HALF_UP);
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

    /** 红字冲销：生成镜像分录并把原分录置为 reversed。 */
    @Transactional
    public List<GlEntry> reverse(DomainCapabilityRequests.GlReversal request) {
        if (request == null || request.getEntryNo() == null || request.getEntryNo().isBlank()) {
            throw new BusinessException("冲销必须指定原凭证号");
        }
        Long siteId = support.requireSiteOwned(request.getSiteId());
        DomainCapabilitySupport.SiteTenant st = support.requireSiteAndTenant(request.getSiteId());
        List<GlEntry> originals = entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getSiteId, siteId)
                .eq(GlEntry::getEntryNo, request.getEntryNo())
                .orderByAsc(GlEntry::getId));
        if (originals.isEmpty()) {
            throw new BusinessException(404, "原凭证不存在: " + request.getEntryNo());
        }
        boolean alreadyReversed = originals.stream()
                .anyMatch(entry -> "reversed".equals(entry.getStatus()));
        if (alreadyReversed) {
            throw new BusinessException(409, "该凭证已冲销，不可重复冲销");
        }
        List<GeneralLedgerEngine.EntryLine> lines = new ArrayList<>();
        for (GlEntry original : originals) {
            lines.add(new GeneralLedgerEngine.EntryLine(original.getAccountCode(),
                    original.getDirection(), original.getAmount(), original.getTaxAmount(),
                    original.getCurrency(), original.getFxRate()));
        }
        String reversalNo = request.getEntryNo() + "-R" + (System.currentTimeMillis() % 100000);
        GeneralLedgerEngine.PostingResult posting = GeneralLedgerEngine.reverse(
                reversalNo, request.getEntryDate(), lines);
        requireAccounts(lines);
        LocalDate entryDate = request.getEntryDate() == null ? LocalDate.now() : request.getEntryDate();
        List<GlEntry> entities = new ArrayList<>(posting.lines().size());
        int lineNo = 0;
        for (GeneralLedgerEngine.EntryLine line : posting.lines()) {
            GlEntry entity = new GlEntry();
            entity.setTenantId(st.tenantId());
            entity.setSiteId(siteId);
            entity.setPeriod(request.getPeriod() == null ? originals.get(0).getPeriod() : request.getPeriod());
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
                    .multiply(line.fxRate()).setScale(4, java.math.RoundingMode.HALF_UP));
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
            throw new BusinessException(409, "冲销凭证号冲突，请重试");
        }
        for (GlEntry original : originals) {
            entryMapper.update(null, new LambdaUpdateWrapper<GlEntry>()
                    .eq(GlEntry::getId, original.getId())
                    .set(GlEntry::getStatus, "reversed"));
        }
        return entities;
    }

    /** 列出账期分录。 */
    public List<GlEntry> listEntries(Long siteId, String period) {
        support.requireSiteOwned(siteId);
        return entryMapper.selectList(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getSiteId, siteId)
                .eq(GlEntry::getPeriod, period)
                .orderByAsc(GlEntry::getEntryNo)
                .orderByAsc(GlEntry::getId));
    }

    private GlAccountingPeriod requirePeriod(Long siteId, String period) {
        if (period == null || period.isBlank()) {
            throw new BusinessException("账期不能为空");
        }
        GlAccountingPeriod entity = periodMapper.selectOne(
                new LambdaQueryWrapper<GlAccountingPeriod>()
                        .eq(GlAccountingPeriod::getSiteId, siteId)
                        .eq(GlAccountingPeriod::getPeriod, period));
        if (entity == null) {
            throw new BusinessException(404, "账期未开启: " + period);
        }
        return entity;
    }

    private long nextEntrySequence(Long siteId, String period) {
        Long count = entryMapper.selectCount(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getSiteId, siteId)
                .eq(GlEntry::getPeriod, period));
        return (count == null ? 0 : count) + 1;
    }
}
