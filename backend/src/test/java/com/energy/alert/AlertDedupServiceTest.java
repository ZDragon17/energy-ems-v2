package com.energy.alert;

import com.energy.alert.entity.AlertRecord;
import com.energy.alert.mapper.AlertRecordMapper;
import com.energy.alert.service.AlertDedupService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * {@link AlertDedupService} 单元测试。
 *
 * <p>纯 Mockito，不连数据库；mock {@link AlertRecordMapper}。
 * 覆盖：同规则 active 存在且在静默窗口内 suppress=true；超过窗口 suppress=false；无 active suppress=false；
 * ack 记录同样属于未恢复：窗口内抑制、窗口外进入合并路径。</p>
 */
@ExtendWith(MockitoExtension.class)
class AlertDedupServiceTest {

    @Mock
    private AlertRecordMapper alertRecordMapper;

    @InjectMocks
    private AlertDedupService alertDedupService;

    @BeforeEach
    void setUp() {
        // @Value("${energy.alert.silence-minutes:30}") 在纯单测里不会被注入，这里手动设为 30 分钟
        ReflectionTestUtils.setField(alertDedupService, "silenceMinutes", 30L);
    }

    @Test
    @DisplayName("同规则 active 记录存在且距上次发生 10 分钟 < 30 分钟窗口 → suppress=true")
    void should_suppressTrue_when_activeWithinSilenceWindow() {
        AlertRecord active = new AlertRecord();
        active.setId(1L);
        active.setRuleId(100L);
        active.setStatus("active");
        active.setOccurTime(LocalDateTime.now().minusMinutes(10));
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(active));

        boolean suppress = alertDedupService.shouldSuppress(100L, 7L, "temperature", new BigDecimal("85"));

        assertTrue(suppress);
    }

    @Test
    @DisplayName("同规则 active 记录存在但距上次发生 60 分钟 > 30 分钟窗口 → suppress=false")
    void should_suppressFalse_when_activeBeyondSilenceWindow() {
        AlertRecord active = new AlertRecord();
        active.setId(1L);
        active.setRuleId(100L);
        active.setStatus("active");
        active.setOccurTime(LocalDateTime.now().minusMinutes(60));
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(active));

        boolean suppress = alertDedupService.shouldSuppress(100L, 7L, "temperature", new BigDecimal("85"));

        assertFalse(suppress);
    }

    @Test
    @DisplayName("无 active 记录 → suppress=false（应放行新建）")
    void should_suppressFalse_when_noActiveRecord() {
        when(alertRecordMapper.selectList(any())).thenReturn(Collections.emptyList());

        boolean suppress = alertDedupService.shouldSuppress(100L, 7L, "temperature", new BigDecimal("85"));

        assertFalse(suppress);
    }

    @Test
    @DisplayName("同规则 ack 记录存在且在静默窗口内 → suppress=true（ack 仍属未恢复，不重复建单）")
    void should_suppressTrue_when_ackWithinSilenceWindow() {
        AlertRecord acked = new AlertRecord();
        acked.setId(2L);
        acked.setRuleId(100L);
        acked.setStatus("ack");
        acked.setOccurTime(LocalDateTime.now().minusMinutes(10));
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(acked));

        boolean suppress = alertDedupService.shouldSuppress(100L, 7L, "temperature", new BigDecimal("85"));

        assertTrue(suppress);
    }

    @Test
    @DisplayName("同规则 ack 记录存在但已超静默窗口 → suppress=false，进入合并路径不新建")
    void should_suppressFalse_when_ackBeyondSilenceWindow() {
        AlertRecord acked = new AlertRecord();
        acked.setId(2L);
        acked.setRuleId(100L);
        acked.setStatus("ack");
        acked.setOccurTime(LocalDateTime.now().minusMinutes(60));
        when(alertRecordMapper.selectList(any())).thenReturn(List.of(acked));

        boolean suppress = alertDedupService.shouldSuppress(100L, 7L, "temperature", new BigDecimal("85"));

        assertFalse(suppress);
    }
}
