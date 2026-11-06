package com.energy.alert;

import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.alert.service.AlertDedupService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AlertDedupService#recoverForRules} 单元测试（值回落自动恢复的批量入口）。
 *
 * <p>覆盖：空规则集直接返回 0；按规则集+设备过滤 active 并置 recovered+recoverTime；
 * deviceId 为空时恢复该批规则下全部 active。</p>
 */
@ExtendWith(MockitoExtension.class)
class AlertDedupRecoverForRulesTest {

    @Mock
    private AlertRecordMapper alertRecordMapper;

    @InjectMocks
    private AlertDedupService alertDedupService;

    @Test
    @DisplayName("空规则集直接返回 0，不查库")
    void emptyRuleIdsReturnsZero() {
        assertEquals(0, alertDedupService.recoverForRules(List.of(), 100L));
        assertEquals(0, alertDedupService.recoverForRules(null, 100L));
        verify(alertRecordMapper, never()).selectList(any());
    }

    @Test
    @DisplayName("scope 内 active 记录批量置 recovered 并写 recoverTime")
    void recoversActiveRecordsForScopedRules() {
        AlertRecord active = new AlertRecord();
        active.setId(296L);
        active.setRuleId(213L);
        active.setStatus("active");
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(active));

        int n = alertDedupService.recoverForRules(List.of(213L, 214L), 100L);

        assertEquals(1, n);
        ArgumentCaptor<AlertRecord> captor = ArgumentCaptor.forClass(AlertRecord.class);
        verify(alertRecordMapper).updateById(captor.capture());
        AlertRecord updated = captor.getValue();
        assertEquals("recovered", updated.getStatus());
        assertTrue(updated.getRecoverTime() != null
                && !updated.getRecoverTime().isAfter(LocalDateTime.now().plusSeconds(1)));
    }

    @Test
    @DisplayName("无 active 记录时返回 0 且不更新")
    void noActiveRecordsNoUpdate() {
        when(alertRecordMapper.selectList(any())).thenReturn(List.of());

        assertEquals(0, alertDedupService.recoverForRules(List.of(213L), 100L));
        verify(alertRecordMapper, never()).updateById(any(AlertRecord.class));
    }

    @Test
    @DisplayName("数值容错：BigDecimal 值不影响恢复路径（合并口径独立于恢复）")
    void valueFieldPreservedOnRecovery() {
        AlertRecord active = new AlertRecord();
        active.setId(1L);
        active.setRuleId(7L);
        active.setStatus("active");
        active.setValue(new BigDecimal("57.1"));
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(active));

        alertDedupService.recoverForRules(List.of(7L), null);

        ArgumentCaptor<AlertRecord> captor = ArgumentCaptor.forClass(AlertRecord.class);
        verify(alertRecordMapper).updateById(captor.capture());
        assertEquals(0, new BigDecimal("57.1").compareTo(captor.getValue().getValue()));
    }
}
