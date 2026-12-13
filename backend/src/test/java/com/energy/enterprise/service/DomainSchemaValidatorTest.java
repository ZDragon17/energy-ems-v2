package com.energy.enterprise.service;

import com.energy.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 领域属性类型校验门禁。 */
class DomainSchemaValidatorTest {

    @Test
    @DisplayName("变压器必填属性与数值范围")
    void transformerAttributes() {
        assertDoesNotThrow(() -> DomainSchemaValidator.validateObject("asset", "transformer",
                Map.of("ratedKva", 1250, "voltageKv", 10)));
        assertThrows(BusinessException.class, () -> DomainSchemaValidator.validateObject("asset", "transformer",
                Map.of("ratedKva", 1250)));
        assertThrows(BusinessException.class, () -> DomainSchemaValidator.validateObject("asset", "transformer",
                Map.of("ratedKva", -1, "voltageKv", 10)));
    }

    @Test
    @DisplayName("财务金额必须带币种和到期日")
    void financeAttributes() {
        assertThrows(BusinessException.class, () -> DomainSchemaValidator.validateObject("finance", "receivable",
                Map.of("amount", 100)));
        assertDoesNotThrow(() -> DomainSchemaValidator.validateObject("finance", "receivable",
                Map.of("amount", 100, "currency", "CNY", "dueDate", "2026-12-31")));
    }

    @Test
    @DisplayName("总账分录借贷科目必填")
    void glEntryAttributes() {
        assertThrows(BusinessException.class, () -> DomainSchemaValidator.validateRelation("finance", "gl_entry",
                Map.of("amount", 100, "currency", "CNY")));
        assertDoesNotThrow(() -> DomainSchemaValidator.validateRelation("finance", "gl_entry",
                Map.of("amount", 100, "currency", "CNY", "debitAccount", "1001", "creditAccount", "2001")));
    }
}
