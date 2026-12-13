package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 总账过账引擎（复式记账）。
 *
 * <p>借贷必平是硬约束：分录批次内借方合计与贷方合计必须相等（按本位币计，
 * 允许 0.01 以内的舍入差，超过即拒绝入账）。红字发票与退款以冲销分录表达：
 * 借贷方向与金额与原分录相反，reversal_of 指向原分录，原分录置 reversed。</p>
 */
public final class GeneralLedgerEngine {

    public static final String ALGORITHM_VERSION = "gl-posting-v1";

    /** 允许的舍入容差（本位币） */
    private static final BigDecimal ROUNDING_TOLERANCE = new BigDecimal("0.01");

    private GeneralLedgerEngine() {
    }

    /** 分录行。 */
    public record EntryLine(
            String accountCode,
            String direction,
            BigDecimal amount,
            BigDecimal taxAmount,
            String currency,
            BigDecimal fxRate) {
    }

    /** 过账结果。 */
    public record PostingResult(
            String entryNo,
            List<EntryLine> lines,
            BigDecimal debitTotal,
            BigDecimal creditTotal,
            BigDecimal baseAmountTotal,
            String algorithmVersion) {
    }

    /** 校验并生成过账结果；借贷不平直接拒绝。 */
    public static PostingResult post(String entryNo, LocalDate entryDate, List<EntryLine> lines) {
        if (lines == null || lines.isEmpty()) {
            throw new BusinessException("分录不能为空");
        }
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        BigDecimal baseTotal = BigDecimal.ZERO;
        List<EntryLine> normalized = new ArrayList<>(lines.size());
        for (EntryLine line : lines) {
            if (line == null || line.accountCode() == null || line.accountCode().isBlank()) {
                throw new BusinessException("分录科目不能为空");
            }
            String direction = line.direction() == null ? "" : line.direction().toLowerCase();
            if (!"debit".equals(direction) && !"credit".equals(direction)) {
                throw new BusinessException("分录方向必须是 debit 或 credit: " + line.direction());
            }
            BigDecimal amount = line.amount() == null ? BigDecimal.ZERO : line.amount();
            if (amount.signum() < 0) {
                throw new BusinessException("分录金额不能为负（红字请用冲销分录）");
            }
            BigDecimal tax = line.taxAmount() == null ? BigDecimal.ZERO : line.taxAmount();
            BigDecimal fx = line.fxRate() == null ? BigDecimal.ONE : line.fxRate();
            if (fx.signum() <= 0) {
                throw new BusinessException("汇率必须大于 0");
            }
            BigDecimal base = amount.add(tax).multiply(fx).setScale(4, RoundingMode.HALF_UP);
            baseTotal = baseTotal.add(base);
            if ("debit".equals(direction)) {
                debit = debit.add(base);
            } else {
                credit = credit.add(base);
            }
            normalized.add(new EntryLine(line.accountCode(), direction, amount, tax,
                    line.currency() == null ? "CNY" : line.currency(), fx));
        }
        BigDecimal difference = debit.subtract(credit).abs();
        if (difference.compareTo(ROUNDING_TOLERANCE) > 0) {
            throw new BusinessException("借贷不平，拒绝过账：借方 " + debit.setScale(4, RoundingMode.HALF_UP)
                    + " / 贷方 " + credit.setScale(4, RoundingMode.HALF_UP)
                    + " / 差额 " + difference.setScale(4, RoundingMode.HALF_UP));
        }
        return new PostingResult(entryNo, normalized,
                debit.setScale(4, RoundingMode.HALF_UP),
                credit.setScale(4, RoundingMode.HALF_UP),
                baseTotal.setScale(4, RoundingMode.HALF_UP),
                ALGORITHM_VERSION);
    }

    /** 生成红字冲销分录：方向与金额取反，reversal 指向原分录。 */
    public static PostingResult reverse(String reversalEntryNo, LocalDate entryDate,
                                        List<EntryLine> originalLines) {
        if (originalLines == null || originalLines.isEmpty()) {
            throw new BusinessException("原分录为空，无法冲销");
        }
        List<EntryLine> reversed = new ArrayList<>(originalLines.size());
        for (EntryLine line : originalLines) {
            String direction = "debit".equalsIgnoreCase(line.direction()) ? "credit" : "debit";
            reversed.add(new EntryLine(line.accountCode(), direction, line.amount(), line.taxAmount(),
                    line.currency(), line.fxRate()));
        }
        return post(reversalEntryNo, entryDate, reversed);
    }
}
