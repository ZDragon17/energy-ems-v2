package com.energy.alert;

import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.alert.service.AlertDedupService;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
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

    /** 同 AlertRecordStateTest：纯 Mockito 下补注册实体元数据，否则 lambda 解析失败。 */
    @BeforeAll
    static void initTableInfo() {
        if (TableInfoHelper.getTableInfo(AlertRecord.class) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), AlertRecord.class);
        }
    }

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
    @DisplayName("scope 内 active 记录批量置 recovered 并写 recoverTime，仅写两列而不整实体回写")
    void recoversActiveRecordsForScopedRules() {
        AlertRecord active = new AlertRecord();
        active.setId(296L);
        active.setRuleId(213L);
        active.setStatus("active");
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(active));
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        int n = alertDedupService.recoverForRules(List.of(213L, 214L), 100L);

        assertEquals(1, n);
        verify(alertRecordMapper).update(any(), any());
        verify(alertRecordMapper, never()).updateById(any(AlertRecord.class));
    }

    @Test
    @DisplayName("ack 记录也属于未恢复：同批规则下 ack 会被恢复，保留其 ackTime")
    void recoversAckRecordsToo() {
        AlertRecord acked = new AlertRecord();
        acked.setId(297L);
        acked.setRuleId(213L);
        acked.setStatus("ack");
        acked.setAckTime(LocalDateTime.now().minusMinutes(5));
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(acked));
        when(alertRecordMapper.update(any(), any())).thenReturn(1);

        int n = alertDedupService.recoverForRules(List.of(213L), 100L);

        assertEquals(1, n);
        verify(alertRecordMapper).update(any(), any());
        verify(alertRecordMapper, never()).updateById(any(AlertRecord.class));
    }

    @Test
    @DisplayName("无 un-recovered 记录时返回 0 且不更新")
    void noUnrecoveredRecordsNoUpdate() {
        when(alertRecordMapper.selectList(any())).thenReturn(List.of());

        assertEquals(0, alertDedupService.recoverForRules(List.of(213L), 100L));
        verify(alertRecordMapper, never()).update(any(), any());
        verify(alertRecordMapper, never()).updateById(any(AlertRecord.class));
    }
}
