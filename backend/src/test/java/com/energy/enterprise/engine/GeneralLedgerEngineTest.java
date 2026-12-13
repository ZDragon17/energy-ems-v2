package com.energy.enterprise.engine;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 总账过账引擎单测。 */
class GeneralLedgerEngineTest {

    private static GeneralLedgerEngine.EntryLine line(String code, String direction, String amount) {
        return new GeneralLedgerEngine.EntryLine(code, direction, new BigDecimal(amount),
                BigDecimal.ZERO, "CNY", BigDecimal.ONE);
    }

    @Test
    @DisplayName("借贷平衡时过账成功")
    void balancedPosting() {
        List<GeneralLedgerEngine.EntryLine> lines = List.of(
                line("1001", "debit", "100"), line("2001", "credit", "100"));
        GeneralLedgerEngine.PostingResult result =
                GeneralLedgerEngine.post("GL-1", LocalDate.now(), lines);
        assertEquals(0, new BigDecimal("100.0000").compareTo(result.debitTotal()));
        assertEquals(0, new BigDecimal("100.0000").compareTo(result.creditTotal()));
    }

    @Test
    @DisplayName("借贷不平拒绝过账")
    void unbalancedRejected() {
        List<GeneralLedgerEngine.EntryLine> lines = List.of(
                line("1001", "debit", "100"), line("2001", "credit", "90"));
        assertThrows(BusinessException.class,
                () -> GeneralLedgerEngine.post("GL-2", LocalDate.now(), lines));
    }

    @Test
    @DisplayName("红字冲销方向与金额相反")
    void reversalMirrorsOriginal() {
        List<GeneralLedgerEngine.EntryLine> original = List.of(
                line("1001", "debit", "100"), line("2001", "credit", "100"));
        GeneralLedgerEngine.PostingResult reversal =
                GeneralLedgerEngine.reverse("GL-1-R", LocalDate.now(), original);
        assertEquals("credit", reversal.lines().get(0).direction());
        assertEquals("debit", reversal.lines().get(1).direction());
    }

    @Test
    @DisplayName("负数金额与非法方向拒绝")
    void invalidLinesRejected() {
        List<GeneralLedgerEngine.EntryLine> negative = List.of(
                line("1001", "debit", "-1"), line("2001", "credit", "-1"));
        assertThrows(BusinessException.class,
                () -> GeneralLedgerEngine.post("GL-3", LocalDate.now(), negative));
        List<GeneralLedgerEngine.EntryLine> badDirection = List.of(
                line("1001", "increase", "1"), line("2001", "credit", "1"));
        assertThrows(BusinessException.class,
                () -> GeneralLedgerEngine.post("GL-4", LocalDate.now(), badDirection));
    }

    @Test
    @DisplayName("多币种按汇率折算本位币后仍需借贷平衡")
    void multiCurrencyBalancedByFxRate() {
        GeneralLedgerEngine.EntryLine usd = new GeneralLedgerEngine.EntryLine("1001", "debit",
                new BigDecimal("100"), BigDecimal.ZERO, "USD", new BigDecimal("7.2"));
        GeneralLedgerEngine.EntryLine cny = new GeneralLedgerEngine.EntryLine("2001", "credit",
                new BigDecimal("720"), BigDecimal.ZERO, "CNY", BigDecimal.ONE);
        GeneralLedgerEngine.PostingResult result = GeneralLedgerEngine.post("GL-5",
                LocalDate.now(), List.of(usd, cny));
        assertEquals(0, new BigDecimal("720.0000").compareTo(result.debitTotal()));
    }
}
